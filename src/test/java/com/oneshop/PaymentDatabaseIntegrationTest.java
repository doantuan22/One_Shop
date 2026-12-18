package com.oneshop;
import com.oneshop.dto.request.*;
import com.oneshop.dto.response.*;
import com.oneshop.entity.*;
import com.oneshop.entity.Order;
import com.oneshop.exception.*;
import com.oneshop.service.fulfillment.*;
import com.oneshop.service.payment.*;
import org.junit.jupiter.api.*;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.*;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.dao.DataIntegrityViolationException;
import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.*;
import java.util.concurrent.*;
import static com.oneshop.FulfillmentFixtures.*;
import static org.assertj.core.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;
/** BE-07: historical case identities/data retained; bodies now verify the V3 contract. See the migration matrix. */
class PaymentDatabaseIntegrationTest extends V3RegressionTestSupport {

    @org.springframework.beans.factory.annotation.Autowired
    com.oneshop.repository.StockReservationRepository reservations;
    @org.springframework.beans.factory.annotation.Autowired
    PaymentTimeoutService timeouts;
    @org.springframework.beans.factory.annotation.Autowired
    com.oneshop.service.inventory.StockReservationService stockReservations;

    @Test
    void scanHonorsStoredExpiryEvenIfConfiguredWindowWasExtended() {
        long id = online();
        jdbc.update("""
                update stock_reservations set created_at=now()-interval 10 minute, expires_at=now()-interval 1 minute
                where order_id=?
                """, id);
        timeouts.scan();
        assertReservation(id, "EXPIRED", 21, 0);
        assertThat(data.orderStatus(id)).isEqualTo("CANCELLED");
    }

    @Test
    void reconciliationRepairsDriftIncludingAnOrphanCounter() {
        var worker = new PaymentTimeoutWorker(timeouts, reservations, stockReservations);
        long id = online();
        long stock = data.storeProduct(SERUM, WH_HCM);
        assertThat(reservations.findInconsistentStockIds()).doesNotContain(stock);
        jdbc.update("update store_products set reserved_quantity=2 where store_product_id=?", stock);
        assertThat(reservations.findInconsistentStockIds()).contains(stock);
        worker.reconcileStock();
        assertReservation(id, "ACTIVE", 21, 1);
        cancel(id);
        jdbc.update("update store_products set reserved_quantity=2 where store_product_id=?", stock);
        assertThat(reservations.findInconsistentStockIds()).contains(stock);
        worker.reconcileStock();
        assertReservation(id, "RELEASED", 21, 0);
    }

    @Test
    void reconciliationSkipsHoldsExceedingPhysicalStock() {
        long id = online();
        jdbc.update("update stock_reservations set quantity=22 where order_id=?", id);
        new PaymentTimeoutWorker(timeouts, reservations, stockReservations).reconcileStock();
        assertReservation(id, "ACTIVE", 21, 1);
    }

    @Test
    void reconciliationPreservesConcurrentHold() throws Exception {
        long id = online();
        long stock = data.storeProduct(SERUM, WH_HCM);
        jdbc.update("update store_products set reserved_quantity=3 where store_product_id=?", stock);
        long other = line(BOB, SERUM, 1, true);
        assertThat(race(
                () -> { new PaymentTimeoutWorker(timeouts, reservations, stockReservations).reconcileStock(); return null; },
                () -> checkout.placeOrder(BOB, request(List.of(other), FulfillmentType.DELIVERY,
                        PaymentMethod.ONLINE, null, null, null)))).containsExactly("ok", "ok");
        assertReservation(id, "ACTIVE", 21, 2);
        assertThat(reservations.findInconsistentStockIds()).doesNotContain(stock);
    }

    @Test
    void concurrentOnlineCheckoutReservesLastWarehouseUnitOnce() throws Exception {
        long a = selected(1, 1);
        long b = line(BOB, SERUM, 1, true);
        var outcomes = race(
                () -> checkout.placeOrder(ALICE, request(List.of(a), FulfillmentType.DELIVERY, PaymentMethod.ONLINE, null, null, null)),
                () -> checkout.placeOrder(BOB, request(List.of(b), FulfillmentType.DELIVERY, PaymentMethod.ONLINE, null, null, null)));
        assertThat(outcomes).containsOnlyOnce("ok");
        assertThat(data.quantityAt(SERUM, WH_HCM)).isOne();
        assertThat(jdbc.queryForObject("select reserved_quantity from store_products where store_product_id=?",
                Integer.class, data.storeProduct(SERUM, WH_HCM))).isOne();
    }

    @Test
    void pendingBelongsToOrderAndUsesItsAmountAndMethod() throws Exception {
        long id=online();var row=data.payment(data.attemptId(id));assertThat(row).containsEntry("order_id",id).containsEntry("method","ONLINE").containsEntry("status","PENDING");
        assertThat(row.get("amount")).isEqualTo(jdbc.queryForObject("select total_amount from orders where order_id=?",BigDecimal.class,id));assertThat(data.orderStatus(id)).isEqualTo("PENDING_PAYMENT");
    }

    @Test
    void repeatedStartReusesPendingAndSchemaRemainsOneToMany() throws Exception {
        long id=online();long attempt=data.attemptId(id);assertThat(paymentService.createOnlinePaymentAttempt(ALICE,id).paymentId()).isEqualTo(attempt);
        assertThat(paymentService.createOnlinePaymentAttempt(ALICE,id).paymentId()).isEqualTo(attempt);assertThat(data.payments(id)).hasSize(1);
    }

    @Test
    void successConsumesReservationWithOnePhysicalMovement() {
        long id = online();
        assertReservation(id, "ACTIVE", 21, 1);
        settle(id, true);
        settle(id, true);
        assertReservation(id, "CONSUMED", 20, 0);
        assertThat(data.orderStatus(id)).isEqualTo("CONFIRMED");
        assertThat(data.paymentStatus(id)).isEqualTo("PAID");
        assertThat(data.orderHistory(id)).isEqualTo(2);
        assertThat(jdbc.queryForObject("select quantity_change from inventory_movements where reference_order_id=?",
                Integer.class, id)).isEqualTo(-1);
    }

    private void assertReservation(long id, String status, int physical, int held) {
        assertThat(jdbc.queryForMap("""
                select r.status, s.quantity, s.reserved_quantity from stock_reservations r
                join store_products s using(store_product_id) where r.order_id=?
                """, id)).containsEntry("status", status).containsEntry("quantity", physical)
                .containsEntry("reserved_quantity", held);
    }

    @Test
    void failedPaymentReleasesWithoutRestocking() {
        long id = online();
        settle(id, false);
        settle(id, false);
        assertReservation(id, "RELEASED", 21, 0);
        assertThat(data.cancelRestores(id)).isZero();
    }

    @ParameterizedTest
    @ValueSource(booleans = {true, false})
    void latePaymentAfterExpiryRechecksAvailability(boolean available) {
        String code = voucher(2);
        long id = promotedOnline(ALICE, code);
        long usage = assertUsage(id, "USED", 1);
        data.ageOrder(id, 16);
        payment.reconcile(id, PaymentReconciliationService.Trigger.TIMEOUT_SCAN);
        assertThat(assertUsage(id, "RELEASED", 0)).isEqualTo(usage);
        assertReservation(id, "EXPIRED", 21, 0);
        if (!available) {
            long other = line(ALICE, SERUM, 21, true);
            checkout.placeOrder(ALICE, request(List.of(other), FulfillmentType.DELIVERY, PaymentMethod.ONLINE, null, null, null));
        }
        settle(id, true);
        settle(id, true);
        assertThat(data.orderStatus(id)).isEqualTo(available ? "CONFIRMED" : "CANCELLED");
        assertThat(data.fulfillmentStatus(part(id))).isEqualTo(data.orderStatus(id));
        assertThat(data.paymentStatus(id)).isEqualTo(available ? "PAID" : "REFUNDED");
        assertReservation(id, available ? "CONSUMED" : "EXPIRED", available ? 20 : 21, available ? 0 : 21);
        assertThat(assertUsage(id, available ? "USED" : "RELEASED", available ? 1 : 0)).isEqualTo(usage);
        assertThat(jdbc.queryForObject("select count(*) from payment_refunds where order_id=?",
                Integer.class, id)).isEqualTo(available ? 0 : 1);
    }

    @ParameterizedTest
    @ValueSource(booleans = {true, false})
    void repeatedLatePaymentRefundsWithoutDeductionWhenVoucherQuotaExhausted(boolean global) {
        String code = voucher(global ? 1 : 2);
        long id = promotedOnline(ALICE, code);
        data.ageOrder(id, 16);
        payment.reconcile(id, PaymentReconciliationService.Trigger.TIMEOUT_SCAN);
        long usage = assertUsage(id, "RELEASED", 0);
        long other = promotedOnline(global ? BOB : ALICE, code);
        settle(id, true);
        settle(id, true);
        assertThat(data.orderStatus(id)).isEqualTo("CANCELLED");
        assertThat(data.paymentStatus(id)).isEqualTo("REFUNDED");
        assertReservation(id, "EXPIRED", 21, 1);
        assertThat(assertUsage(id, "RELEASED", 1)).isEqualTo(usage);
        assertUsage(other, "USED", 1);
        assertThat(jdbc.queryForObject("select count(*) from payment_refunds where order_id=?", Integer.class, id)).isOne();
        assertThat(jdbc.queryForObject("select count(*) from inventory_movements where reference_order_id=?",
                Integer.class, id)).isZero();
    }

    private String voucher(int limit) {
        data.isolate(SERUM, WH_HCM, 21);
        String code = "LATE" + System.nanoTime();
        jdbc.update("""
                insert into promotions(code, name, discount_type, discount_value, min_order_amount,
                                       usage_limit, used_count, per_user_limit, status)
                values (?, ?, 'FIXED', 1000, 0, ?, 0, 1, 'ACTIVE')
                """, code, code, limit);
        return code;
    }

    private long promotedOnline(String email, String code) {
        long item = line(email, SERUM, 1, true);
        return checkout.placeOrder(email, new PlaceOrderRequest(List.of(item), FulfillmentType.DELIVERY,
                PaymentMethod.ONLINE, "Customer", "0912345678", ADDRESS, null, null, null, code))
                .orders().getFirst().orderId();
    }

    private long assertUsage(long orderId, String status, int count) {
        var row = jdbc.queryForMap("""
                select u.usage_id, u.status, u.released_at, p.used_count from promotion_usages u
                join promotions p using(promotion_id) join orders o on o.checkout_id=u.checkout_id
                where o.order_id=?
                """, orderId);
        assertThat(row).containsEntry("status", status).containsEntry("used_count", count);
        assertThat(row.get("released_at") == null).isEqualTo(status.equals("USED"));
        return ((Number) row.get("usage_id")).longValue();
    }

    @Test
    void failureCancelsAndRestoresEverySnapshotToItsOwnStoreProduct() throws Exception {
        long id=data.onlineTwoStores("OS-THUDUC",SERUM,"OS-GOVAP",SHAMPOO);settle(id,false);
        assertThat(data.orderStatus(id)).isEqualTo("CANCELLED");assertThat(data.cancelRestores(id)).isEqualTo(2);
        assertThat(data.quantityAt(SERUM,"OS-THUDUC")).isEqualTo(20);assertThat(data.quantityAt(SHAMPOO,"OS-GOVAP")).isEqualTo(20);
    }

    @ParameterizedTest
        @ValueSource(booleans = {true, false})
    void duplicateResultDoesNotRepeatAnyWrites(boolean success) throws Exception {
        long id=online();settle(id,success);var before=state(id);settle(id,success);assertThat(state(id)).isEqualTo(before);
        assertThat(data.cancelRestores(id)).isZero();assertThat(data.successfulPayments(id)).isEqualTo(success?1:0);
    }

    @Test
    void ownershipAndMissingIdsAreCheckedForEveryOperation() throws Exception {
        long id=online();var before=state(id);assertThatThrownBy(()->paymentService.getOrderPayments(BOB,id)).isInstanceOf(ResourceNotFoundException.class);
        assertThatThrownBy(()->payment.simulate(BOB,id,data.attemptId(id),PaymentReconciliationService.SimulatedResult.SUCCESS)).isInstanceOf(ResourceNotFoundException.class);
        assertThatThrownBy(()->payment.simulate(ALICE,id,Long.MAX_VALUE,PaymentReconciliationService.SimulatedResult.SUCCESS)).isInstanceOf(ResourceNotFoundException.class);assertThat(state(id)).isEqualTo(before);
    }

    @ParameterizedTest
        @ValueSource(strings = {"amount", "method"})
    void inconsistentPaymentIsRefusedWithoutMutation(String field) throws Exception {
        long id=online();if(field.equals("amount"))jdbc.update("update payments set amount=amount+1 where order_id=?",id);else jdbc.update("update payments set method='COD' where order_id=?",id);
        unchanged(id,()->settle(id,true),RuntimeException.class);assertThat(data.orderStatus(id)).isEqualTo("PENDING_PAYMENT");assertThat(data.successfulPayments(id)).isZero();
    }

    @ParameterizedTest
        @EnumSource(value = PaymentMethod.class, names = {"COD", "PAY_AT_STORE"})
    void offlineOrdersStayConfirmedUnpaid(PaymentMethod method) throws Exception {
        long id=single(method==PaymentMethod.COD?FulfillmentType.DELIVERY:FulfillmentType.STORE_PICKUP,method,false);
        assertThat(data.orderStatus(id)).isEqualTo("CONFIRMED");assertThat(data.paymentStatus(id)).isEqualTo("UNPAID");assertThat(data.payments(id)).isEmpty();timeouts.scan();assertThat(data.orderStatus(id)).isEqualTo("CONFIRMED");
    }

    @Test
    void orderNoLongerPendingCannotCompletePayment() throws Exception {
        long id=online();settle(id,true);act(id,FulfillmentAction.PREPARE);var before=state(id);
        assertThat(payment.simulate(ALICE,id,data.attemptId(id),PaymentReconciliationService.SimulatedResult.SUCCESS)).isEqualTo(com.oneshop.service.payment.PaymentOutcome.ALREADY_PAID);assertThat(state(id)).isEqualTo(before);
    }

    @ParameterizedTest
        @ValueSource(booleans = {true, false})
    void paymentDoesNotChangeOtherOrdersInSameCheckout(boolean success) throws Exception {
        long neighbor=cod();var before=jdbc.queryForMap("select * from orders where order_id=?",neighbor);long id=online();settle(id,success);
        assertThat(jdbc.queryForMap("select * from orders where order_id=?",neighbor)).isEqualTo(before);assertThat(data.successfulPayments(neighbor)).isZero();
    }

    @Test
    void secondRestoreFailureRollsBackFirstFlushedItemPaymentOrderAndAudit() throws Exception {
        long id=data.onlineTwoStores("OS-THUDUC",SERUM,"OS-GOVAP",SHAMPOO);var before=state(id);
        var calls=new java.util.concurrent.atomic.AtomicInteger();doAnswer(i->{Object result=i.getArgument(0);entityManager.persist(result);entityManager.flush();if(calls.incrementAndGet()==2)throw new IllegalStateException("second restoration");return result;}).when(movementRows).save(any());
        assertThatThrownBy(()->settle(id,false)).isInstanceOf(IllegalStateException.class);reset(movementRows);assertThat(state(id)).isEqualTo(before);
    }

    @ParameterizedTest
        @ValueSource(booleans = {true, false})
    void historyFailureRollsBackWholeResult(boolean success) throws Exception {
        long id=online();var before=state(id);doAnswer(i->{Object result=i.getArgument(0);entityManager.persist(result);entityManager.flush();throw new IllegalStateException("history flushed");}).when(orderHistory).save(any());
        assertThatThrownBy(()->settle(id,success)).isInstanceOf(IllegalStateException.class);reset(orderHistory);assertThat(state(id)).isEqualTo(before);
    }

    @ParameterizedTest
        @ValueSource(booleans = {true, false})
    void concurrentSameResultTransitionsAndRestoresAtMostOnce(boolean success) throws Exception {
        long id=online();var results=race(()->{settle(id,success);return null;},()->{settle(id,success);return null;});assertThat(results).containsExactly("ok","ok");
        assertThat(data.successfulPayments(id)).isEqualTo(success?1:0);assertThat(data.cancelRestores(id)).isZero();
    }

    @Test
    void concurrentStartCreatesOnePendingAttempt() throws Exception {
        long id=online();var results=race(()->paymentService.createOnlinePaymentAttempt(ALICE,id),()->paymentService.createOnlinePaymentAttempt(ALICE,id));assertThat(results).containsExactly("ok","ok");assertThat(data.payments(id)).hasSize(1);
    }

    @Test
    void concurrentFailuresOfDifferentOrdersSharingStockDoNotLoseRestores() throws Exception {
        data.isolate(SERUM,WH_HCM,10);long a=line(ALICE,SERUM,1,true);long first=checkout.placeOrder(ALICE,request(List.of(a),FulfillmentType.DELIVERY,PaymentMethod.ONLINE,null,null,null)).orders().getFirst().orderId();
        long b=line(ALICE,SERUM,1,true);long second=checkout.placeOrder(ALICE,request(List.of(b),FulfillmentType.DELIVERY,PaymentMethod.ONLINE,null,null,null)).orders().getFirst().orderId();
        assertReservation(first, "ACTIVE", 10, 2);
        assertThat(race(()->{settle(first,false);return null;},()->{settle(second,false);return null;})).containsExactly("ok","ok");
        assertReservation(first, "RELEASED", 10, 0);
        assertReservation(second, "RELEASED", 10, 0);
    }

    @Test
    void conflictingConcurrentResultsHaveOneWinner() throws Exception {
        long id=online();var results=race(()->{settle(id,true);return null;},()->{settle(id,false);return null;});
        assertThat(results).allMatch(x->x.equals("ok")||x instanceof PaymentConflictException);assertThat(data.orderStatus(id)).isIn("CONFIRMED","CANCELLED");
        assertThat(data.successfulPayments(id)).isBetween(0,1);assertThat(data.cancelRestores(id)).isBetween(0,1);
        if(data.orderStatus(id).equals("CANCELLED")&&data.successfulPayments(id)==1)assertThat(data.paymentStatus(id)).isEqualTo("REFUNDED");
    }

    @ParameterizedTest
        @ValueSource(booleans = {true, false})
    void httpWorkflowIgnoresForgedFieldsAndShowsResult(boolean success) throws Exception {
        long id=online();var result=postAs(ALICE,"/orders/"+id+"/payments/"+data.attemptId(id)+"/simulate","scenario="+(success?"SUCCESS":"FAILED")+"&amount=1&paid_at=2099-01-01&payment_status=PAID&storeId=2",true);
        assertThat(result.statusCode()).isEqualTo(302);assertThat(data.orderStatus(id)).isEqualTo(success?"CONFIRMED":"CANCELLED");assertThat(getAs(ALICE,"/orders/"+id+"/payments").statusCode()).isEqualTo(200);
    }

    @Test
    void httpOwnershipAndPaymentOrderMismatchReturn404() throws Exception {
        long first=online(),second=online();assertThat(getAs(BOB,"/orders/"+first+"/payments").statusCode()).isEqualTo(404);
        assertThat(postAs(ALICE,"/orders/"+first+"/payments/"+data.attemptId(second)+"/simulate","scenario=SUCCESS",true).statusCode()).isEqualTo(404);assertThat(data.successfulPayments(first)).isZero();
    }

    @Test
    void csrfRequiredForStartAndBothResultsEvenWithBearer() throws Exception {
        long id=online();String path="/orders/"+id+"/payments/"+data.attemptId(id)+"/simulate";var before=state(id);
        assertThat(postAs(ALICE,path,"scenario=SUCCESS",false).statusCode()).isEqualTo(403);assertThat(send("POST",path,"scenario=FAILED","Authorization","Bearer "+cookie(ALICE).substring("ONESHOP_TOKEN=".length())).statusCode()).isEqualTo(403);
        assertThat(state(id)).isEqualTo(before);
    }

    @ParameterizedTest
        @ValueSource(strings = {"guest", "staff.thuduc@example.com", "admin@example.com"})
    void clientPaymentRoutesAreCustomerOnly(String email) throws Exception {
        long id=online();String actor=email.equals("guest")?null:email;assertThat(getAs(actor,"/orders/"+id+"/payments").statusCode()).isEqualTo(actor==null?302:403);
        assertThat(data.orderStatus(id)).isEqualTo("PENDING_PAYMENT");
    }

    @ParameterizedTest
        @EnumSource(value = PaymentMethod.class, names = {"COD", "PAY_AT_STORE"})
    void httpOfflineOrderHasNoOnlineControlsAndCannotStart(PaymentMethod method) throws Exception {
        long id=single(method==PaymentMethod.COD?FulfillmentType.DELIVERY:FulfillmentType.STORE_PICKUP,method,false);var page=getAs(ALICE,"/orders/"+id+"/payments");assertThat(page.statusCode()).isEqualTo(200);
        assertThat(page.body()).doesNotContain("/simulate");assertThatThrownBy(()->paymentService.createOnlinePaymentAttempt(ALICE,id)).isInstanceOf(BadRequestException.class);assertThat(data.payments(id)).isEmpty();
    }
}
