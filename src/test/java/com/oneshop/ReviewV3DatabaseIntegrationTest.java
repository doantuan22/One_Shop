package com.oneshop;

import com.oneshop.dto.request.ReviewRequest;
import com.oneshop.entity.VisibilityStatus;
import com.oneshop.exception.BadRequestException;
import com.oneshop.exception.ResourceNotFoundException;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.NullSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.security.access.AccessDeniedException;

import static com.oneshop.FulfillmentFixtures.*;
import static org.assertj.core.api.Assertions.*;

/** BE06-01..27: real checkout, payment and per-branch delivery; committed then fully restored. */
class ReviewV3DatabaseIntegrationTest extends ReviewV3TestSupport {
    @Test void completedPartIsReviewableWhileOtherPartShips() {
        long order = partiallyReceived(false);
        long first = item(order, "OS-THUDUC"), second = item(order, "OS-GOVAP");
        var response = submit(first);
        var stored = jdbc.queryForMap("select * from reviews where review_id=?", response.id());
        assertThat(stored.get("order_item_id")).isEqualTo(first);
        assertThat(stored.get("order_id")).isEqualTo(order);
        assertThat(customer(ALICE, () -> reviews.getOrderReviewItems(ALICE, order)))
                .singleElement().satisfies(i -> { assertThat(i.orderItemId()).isEqualTo(first); assertThat(i.reviewed()).isTrue(); });
        assertThatThrownBy(() -> submit(second)).isInstanceOf(BadRequestException.class);
        assertThat(data.orderStatus(order)).isEqualTo("PARTIALLY_COMPLETED");
    }

    @Test void sameSkuReceivedLineDoesNotGrantPermissionForShippingLine() {
        long order = partiallyReceived(true);
        submit(item(order, "OS-THUDUC"));
        assertThatThrownBy(() -> submit(item(order, "OS-GOVAP"))).isInstanceOf(BadRequestException.class);
        assertThat(count("select count(*) from reviews where order_id=?", order)).isEqualTo(1);
    }

    @Test void sameSkuFromTwoCompletedStoresHasTwoDistinctReviewsAndReplyScopes() {
        long order = partiallyReceived(true);
        long a = submit(item(order, "OS-THUDUC")).id();
        receive(order, "OS-GOVAP");
        long b = submit(item(order, "OS-GOVAP")).id();
        reply(ADMIN, a, "Phản hồi A");
        reply(ADMIN, b, "Phản hồi B");
        assertThatThrownBy(() -> reply(STAFF_THUDUC, b, "Sai nguồn")).isInstanceOf(AccessDeniedException.class);
        assertThat(count("select count(*) from reviews where order_id=?", order)).isEqualTo(2);
        var publicRows = reviews.getProductReviews(data.productId(SERUM)).latest();
        assertThat(publicRows).filteredOn(r -> r.id().equals(a) || r.id().equals(b)).hasSize(2);
        assertThat(publicRows).filteredOn(r -> r.id().equals(b)).singleElement()
                .satisfies(r -> assertThat(r.replyStoreName()).isEqualTo("OneShop Gò Vấp"));
    }

    @Test void duplicateItemRejectedEvenAfterModerationHidesTheOriginal() {
        long order = partiallyReceived(false), line = item(order, "OS-THUDUC");
        long review = submit(line).id();
        admin(() -> { adminReviews.setStatus(review, VisibilityStatus.HIDDEN); return null; });
        assertThatThrownBy(() -> submit(line)).isInstanceOf(BadRequestException.class);
        assertThat(count("select count(*) from reviews where order_item_id=?", line)).isEqualTo(1);
    }

    @Test void customerCannotReviewAnotherCustomersItemOrForgeEmail() {
        long order = partiallyReceived(false), line = item(order, "OS-THUDUC");
        assertThatThrownBy(() -> submit(BOB, line, 5, "Không phải của tôi", null)).isInstanceOf(ResourceNotFoundException.class);
        assertThatThrownBy(() -> customer(BOB, () -> reviews.submit(ALICE, new ReviewRequest(null, 5, null, line), order)))
                .isInstanceOf(AccessDeniedException.class);
        assertThatThrownBy(() -> customer(BOB, () -> reviews.getProductReviewItems(ALICE, data.productId(SERUM))))
                .isInstanceOf(AccessDeniedException.class);
    }

    @Test void orderAndProductContextCannotBeForged() {
        long order = partiallyReceived(false), line = item(order, "OS-THUDUC");
        assertThatThrownBy(() -> submit(ALICE, line, 5, null, order + 12345)).isInstanceOf(ResourceNotFoundException.class);
        assertThatThrownBy(() -> customer(ALICE, () -> reviews.submit(ALICE,
                new ReviewRequest(data.productId(SHAMPOO), 5, null, line), order))).isInstanceOf(ResourceNotFoundException.class);
        assertThatThrownBy(() -> customer(ALICE, () -> reviews.submit(ALICE, new ReviewRequest(1L, 5, null), order)))
                .isInstanceOf(BadRequestException.class);
    }

    @Test void noPartReceivedMeansNoFormsAndSubmissionRefused() {
        long order = order(false);
        assertThat(customer(ALICE, () -> reviews.getOrderReviewItems(ALICE, order))).isEmpty();
        assertThatThrownBy(() -> submit(item(order, "OS-THUDUC"))).isInstanceOf(BadRequestException.class);
    }

    @ParameterizedTest @NullSource @ValueSource(ints = {0, 6, -1})
    void invalidRatingRefusedAtServiceBoundary(Integer rating) {
        long order = partiallyReceived(false);
        assertThatThrownBy(() -> submit(ALICE, item(order, "OS-THUDUC"), rating, null, order))
                .isInstanceOf(BadRequestException.class);
        assertThat(count("select count(*) from reviews where order_id=?", order)).isZero();
    }

    @Test void contentBoundaryAndEscapableMarkupAreStoredAsPlainText() {
        long order = partiallyReceived(false), line = item(order, "OS-THUDUC");
        assertThatThrownBy(() -> submit(ALICE, line, 5, "x".repeat(1001), order)).isInstanceOf(BadRequestException.class);
        assertThatThrownBy(() -> submit(ALICE, line, 5, "bad\u0000text", order)).isInstanceOf(BadRequestException.class);
        var row = submit(ALICE, line, 1, " <script>x</script> ", order);
        assertThat(row.comment()).isEqualTo("<script>x</script>");
    }

    @Test void refundOrCancellationNeverGrantsReviewEligibility() {
        long order = partiallyReceived(false), line = item(order, "OS-THUDUC");
        jdbc.update("update orders set payment_status='REFUNDED' where order_id=?", order);
        assertThatThrownBy(() -> submit(line)).isInstanceOf(BadRequestException.class);
        assertThat(customer(ALICE, () -> reviews.getOrderReviewItems(ALICE, order))).isEmpty();
    }

    @Test void inactiveCustomerIsRejectedEvenWithAStaleAuthenticatedContext() {
        long order = partiallyReceived(false), line = item(order, "OS-THUDUC");
        jdbc.update("update users set status='INACTIVE' where email=?", ALICE);
        assertThatThrownBy(() -> submit(line)).isInstanceOf(AccessDeniedException.class);
    }

    @Test void adminCreatesAndEditsOneDedicatedReplyWithoutEditingTheReview() {
        long order = partiallyReceived(false), id = submit(item(order, "OS-THUDUC")).id();
        var before = jdbc.queryForMap("select * from reviews where review_id=?", id);
        reply(ADMIN, id, "  Cảm ơn bạn  ");
        var first = jdbc.queryForMap("select * from review_replies where review_id=?", id);
        reply(ADMIN, id, "Đã cập nhật");
        var second = jdbc.queryForMap("select * from review_replies where review_id=?", id);
        assertThat(second.get("reply_id")).isEqualTo(first.get("reply_id"));
        assertThat(second.get("created_at")).isEqualTo(first.get("created_at"));
        assertThat(second.get("staff_user_id")).isEqualTo(userId(ADMIN));
        assertThat(second.get("content")).isEqualTo("Đã cập nhật");
        assertThat(jdbc.queryForMap("select * from reviews where review_id=?", id)).isEqualTo(before);
        assertThatThrownBy(() -> reply(STAFF_THUDUC, id, "Nhân viên không còn quyền")).isInstanceOf(AccessDeniedException.class);
    }

    @Test void adminReplyDoesNotDependOnStaffStoreQueue() {
        long order = partiallyReceived(false), id = submit(item(order, "OS-THUDUC")).id();
        assertThat(jdbc.queryForObject("select store_id from orders where order_id=?", Long.class, order)).isNull();
        reply(ADMIN, id, "Quản trị viên phản hồi");
        assertThat(jdbc.queryForObject("select content from review_replies where review_id=?", String.class, id))
                .isEqualTo("Quản trị viên phản hồi");
    }

    @Test void adminRepliesForAnyStoreAndStaffNeverReplies() {
        long order = partiallyReceived(true), a = submit(item(order, "OS-THUDUC")).id();
        receive(order, "OS-GOVAP");
        long b = submit(item(order, "OS-GOVAP")).id();
        assertThatThrownBy(() -> reply(STAFF_QUAN7, a, "Chưa được giao")).isInstanceOf(AccessDeniedException.class);
        reply(ADMIN, a, "Nguồn A");
        reply(ADMIN, b, "Nguồn B");
        assertThat(count("select count(*) from review_replies where review_id in (?,?)", a, b)).isEqualTo(2);
    }

    @Test void staffAccountOrInactiveAdminCannotReply() {
        long order = partiallyReceived(false), id = submit(item(order, "OS-THUDUC")).id();
        assertThatThrownBy(() -> reply(STAFF_THUDUC, id, "No")).isInstanceOf(AccessDeniedException.class);
        jdbc.update("update users set status='INACTIVE' where email=?", ADMIN);
        assertThatThrownBy(() -> reply(ADMIN, id, "No")).isInstanceOf(AccessDeniedException.class);
    }

    @Test void legacyWithoutOrderItemIsVisibleToAdminAndPublicButNotStaff() {
        long product = data.productId(SERUM);
        jdbc.update("insert into reviews(user_id,product_id,rating,comment,reply,replied_by,replied_at) "
                + "values(?,?,4,'Lịch sử V2','Phản hồi V2',?,CURRENT_TIMESTAMP(6))", userId(ALICE), product, userId(STAFF_THUDUC));
        long id = jdbc.queryForObject("select max(review_id) from reviews", Long.class);
        var original = jdbc.queryForMap("select * from reviews where review_id=?", id);
        assertThatThrownBy(() -> reply(STAFF_THUDUC, id, "Không đoán nguồn")).isInstanceOf(AccessDeniedException.class);
        assertThatThrownBy(() -> reply(ADMIN, id, "Không đoán nguồn")).isInstanceOf(AccessDeniedException.class);
        assertThat(admin(() -> adminReviews.getReviews(0)).getContent()).filteredOn(r -> r.id().equals(id))
                .singleElement().satisfies(r -> { assertThat(r.storeName()).isNull(); assertThat(r.reply()).isEqualTo("Phản hồi V2"); });
        assertThat(reviews.getProductReviews(product).latest()).anyMatch(r -> r.id().equals(id) && r.replyStoreName() == null);
        assertThat(jdbc.queryForMap("select * from reviews where review_id=?", id)).isEqualTo(original);
    }

    @Test void sourceMismatchCannotGrantReplyAuthorityOrAcceptCustomerSubmission() {
        long order = partiallyReceived(false), line = item(order, "OS-THUDUC");
        long id = submit(line).id();
        jdbc.update("update order_items set fulfillment_id=? where order_item_id=?", data.fulfillmentOf(order, "OS-GOVAP"), line);
        assertThatThrownBy(() -> reply(STAFF_GOVAP, id, "Nguồn giả")).isInstanceOf(AccessDeniedException.class);
        assertThatThrownBy(() -> reply(ADMIN, id, "Nguồn giả")).isInstanceOf(AccessDeniedException.class);
    }

    @Test void aFulfillmentFromAnotherOrderCannotBeUsedAsThePurchasedSource() {
        long first = partiallyReceived(false), second = partiallyReceived(false);
        long line = item(first, "OS-THUDUC");
        jdbc.update("update order_items set fulfillment_id=? where order_item_id=?",
                data.fulfillmentOf(second, "OS-THUDUC"), line);
        assertThatThrownBy(() -> submit(line)).isInstanceOf(BadRequestException.class);
        assertThat(count("select count(*) from reviews where order_item_id=?", line)).isZero();
    }

    @Test void inconsistentHistoricalUserOrProductNeverGrantsReplyAuthority() {
        long order = partiallyReceived(false), id = submit(item(order, "OS-THUDUC")).id();
        jdbc.update("update reviews set product_id=? where review_id=?", data.productId(SHAMPOO), id);
        assertThatThrownBy(() -> reply(STAFF_THUDUC, id, "Sai Product")).isInstanceOf(AccessDeniedException.class);
        assertThatThrownBy(() -> reply(ADMIN, id, "Sai Product")).isInstanceOf(AccessDeniedException.class);
        jdbc.update("update reviews set product_id=?,user_id=? where review_id=?", data.productId(SERUM), userId(BOB), id);
        assertThatThrownBy(() -> reply(STAFF_THUDUC, id, "Sai Customer")).isInstanceOf(AccessDeniedException.class);
    }

    @Test void editingAProvenLegacyReviewPreservesItsOriginalReplyColumns() {
        long order = partiallyReceived(false), id = submit(item(order, "OS-THUDUC")).id();
        jdbc.update("update reviews set reply='Phản hồi lịch sử',replied_by=?,replied_at=CURRENT_TIMESTAMP(6) where review_id=?",
                userId(STAFF_THUDUC), id);
        var original = jdbc.queryForMap("select * from reviews where review_id=?", id);
        reply(ADMIN, id, "Phản hồi mới");
        assertThat(jdbc.queryForMap("select * from reviews where review_id=?", id)).isEqualTo(original);
        assertThat(admin(() -> adminReviews.getReviews(0)).getContent()).filteredOn(r -> r.id().equals(id))
                .singleElement().satisfies(r -> {
                    assertThat(r.reply()).isEqualTo("Phản hồi mới");
                    assertThat(r.legacyReply()).isEqualTo("Phản hồi lịch sử");
                });
    }

    @Test void invalidReplyAndRolledBackReplyEditKeepTheExistingReply() {
        long order = partiallyReceived(false), id = submit(item(order, "OS-THUDUC")).id();
        reply(ADMIN, id, "Đã lưu trước đó");
        var original = jdbc.queryForMap("select * from review_replies where review_id=?", id);
        for (String text : new String[]{" ", "x".repeat(1001), "bad\u0000text"}) {
            assertThatThrownBy(() -> reply(ADMIN, id, text)).isInstanceOf(BadRequestException.class);
        }
        assertThatThrownBy(() -> tx.execute(status -> {
            reply(ADMIN, id, "Sửa rồi rollback");
            throw new IllegalStateException("after update flush");
        })).isInstanceOf(IllegalStateException.class);
        assertThat(jdbc.queryForMap("select * from review_replies where review_id=?", id)).isEqualTo(original);
    }

    @Test void adminRepliesModerationPreservesReplyAndStaffCannotReply() {
        long order = partiallyReceived(false), id = submit(item(order, "OS-THUDUC")).id();
        reply(ADMIN, id, "Phản hồi chính thức");
        var before = jdbc.queryForMap("select * from review_replies where review_id=?", id);
        admin(() -> { adminReviews.setStatus(id, VisibilityStatus.HIDDEN); return null; });
        assertThat(reviews.getProductReviews(data.productId(SERUM)).latest()).noneMatch(r -> r.id().equals(id));
        assertThatThrownBy(() -> reply(STAFF_THUDUC, id, "Nhân viên không sửa đánh giá")).isInstanceOf(AccessDeniedException.class);
        assertThatThrownBy(() -> reply(ADMIN, id, "Đánh giá ẩn không phản hồi")).isInstanceOf(AccessDeniedException.class);
        admin(() -> { adminReviews.setStatus(id, VisibilityStatus.ACTIVE); return null; });
        assertThat(jdbc.queryForMap("select * from review_replies where review_id=?", id)).isEqualTo(before);
    }

    @Test void unauthorizedRolesCannotModerateOrSubmit() {
        long order = partiallyReceived(false), id = submit(item(order, "OS-THUDUC")).id();
        assertThatThrownBy(() -> customer(ALICE, () -> { adminReviews.setStatus(id, VisibilityStatus.HIDDEN); return null; }))
                .isInstanceOf(AccessDeniedException.class);
        assertThatThrownBy(() -> data.asStaff(STAFF_THUDUC, () -> reviews.submit(ALICE,
                new ReviewRequest(null, 5, null, item(order, "OS-GOVAP")), order))).isInstanceOf(AccessDeniedException.class);
    }

    @Test void reviewAndReplyFlushesRollbackAtomically() {
        long order = partiallyReceived(false), line = item(order, "OS-THUDUC");
        assertThatThrownBy(() -> tx.execute(status -> {
            submit(line);
            assertThat(count("select count(*) from reviews where order_item_id=?", line)).isEqualTo(1);
            throw new IllegalStateException("forced after SQL flush");
        })).isInstanceOf(IllegalStateException.class);
        assertThat(count("select count(*) from reviews where order_item_id=?", line)).isZero();
        long id = submit(line).id();
        assertThatThrownBy(() -> tx.execute(status -> {
            reply(ADMIN, id, "Sẽ rollback");
            assertThat(count("select count(*) from review_replies where review_id=?", id)).isEqualTo(1);
            throw new IllegalStateException("forced after Reply flush");
        })).isInstanceOf(IllegalStateException.class);
        assertThat(count("select count(*) from review_replies where review_id=?", id)).isZero();
    }

    @Test void sqlUniqueAndForeignKeysRejectInvalidRowsWithoutAffectingExistingRows() {
        long order = partiallyReceived(false), line = item(order, "OS-THUDUC");
        long id = submit(line).id();
        assertThatThrownBy(() -> jdbc.update("insert into reviews(user_id,product_id,order_item_id,rating) values(?,?,?,5)",
                userId(ALICE), data.productId(SERUM), line)).isInstanceOf(DataIntegrityViolationException.class);
        assertThatThrownBy(() -> jdbc.update("insert into reviews(user_id,product_id,order_item_id,rating) values(?,?,?,5)",
                userId(ALICE), data.productId(SERUM), Long.MAX_VALUE)).isInstanceOf(DataIntegrityViolationException.class);
        reply(ADMIN, id, "Một phản hồi");
        assertThatThrownBy(() -> jdbc.update("insert into review_replies(review_id,staff_user_id,content) values(?,?,'Trùng')",
                id, userId(ADMIN))).isInstanceOf(DataIntegrityViolationException.class);
        assertThatThrownBy(() -> jdbc.update("insert into reviews(user_id,product_id,rating) values(?,?,6)",
                userId(BOB), data.productId(SERUM))).matches(MySqlFixtures::isCheckViolation);
        long unReplied = submit(itemAfterReceivingOtherPart(order)).id();
        assertThatThrownBy(() -> jdbc.update("insert into review_replies(review_id,staff_user_id,content) values(?,?,'FK')",
                unReplied, Long.MAX_VALUE)).isInstanceOf(DataIntegrityViolationException.class);
        assertThat(count("select count(*) from review_replies where review_id=?", id)).isEqualTo(1);
    }

    private long itemAfterReceivingOtherPart(long order) {
        receive(order, "OS-GOVAP");
        return item(order, "OS-GOVAP");
    }
}

