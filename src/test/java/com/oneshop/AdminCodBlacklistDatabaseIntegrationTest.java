package com.oneshop;

import com.oneshop.dto.request.PlaceOrderRequest;
import com.oneshop.dto.response.CheckoutPreviewResponse;
import com.oneshop.dto.response.CheckoutResultResponse;
import com.oneshop.entity.CodBlacklist;
import com.oneshop.entity.FulfillmentType;
import com.oneshop.entity.PaymentMethod;
import com.oneshop.exception.BadRequestException;
import com.oneshop.repository.CodBlacklistRepository;
import com.oneshop.service.cod.CodPolicyService;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIf;
import org.springframework.beans.factory.annotation.Autowired;

import java.net.http.HttpResponse;
import java.util.List;

import static com.oneshop.FulfillmentFixtures.*;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * D1b end-to-end HTTP + DB test: admin creates/searches/duplicates/removes COD blacklist entries (manually and from an
 * order id), non-admin gets 403, and customer COD checkout is blocked after adding an entry.
 */
@EnabledIf("com.oneshop.DatabaseFoundationIntegrationTest#databaseConfigured")
class AdminCodBlacklistDatabaseIntegrationTest extends V3RegressionTestSupport {

    @Autowired
    private CodBlacklistRepository blacklistRepository;

    @Autowired
    private com.oneshop.repository.UserRepository userRepository;

    @Autowired
    private CodPolicyService codPolicyService;

    @Test
    @DisplayName("D1b-H1 non-admin roles receive 403 on blacklist routes")
    void nonAdminForbidden() throws Exception {
        for (String actor : List.of(ALICE, STAFF_THUDUC, STAFF_WH)) {
            assertThat(getAs(actor, "/admin/cod-blacklist").statusCode()).isEqualTo(403);
            assertThat(postAs(actor, "/admin/cod-blacklist",
                    "phone=0912345678&reason=" + enc("Thử quyền"), true).statusCode()).isEqualTo(403);
            assertThat(postAs(actor, "/admin/cod-blacklist/from-order",
                    "orderId=1&reason=" + enc("Thử quyền"), true).statusCode()).isEqualTo(403);
            assertThat(postAs(actor, "/admin/cod-blacklist/1/delete", "", true).statusCode()).isEqualTo(403);
        }
    }

    @Test
    @DisplayName("D1b-H2 admin create, duplicate rejection, checkout COD block, and removal over real HTTP + MySQL")
    void adminCreateDuplicateRemoveBlocksAndUnblocksCheckout() throws Exception {
        String rawPhone = "+84 988 777 666";
        String canonicalPhone = "0988777666";

        HttpResponse<String> created = postAs(ADMIN, "/admin/cod-blacklist",
                "phone=" + enc(rawPhone) + "&address=&reason=" + enc("Bom hàng nhiều lần"), true);
        assertThat(created.statusCode()).isEqualTo(302);
        assertThat(created.headers().firstValue("Location").orElseThrow())
                .endsWith("/admin/cod-blacklist?success=created");

        CodBlacklist entry = blacklistRepository.findExact(canonicalPhone, null).orElseThrow();
        assertThat(entry.getCreatedBy().getId()).isEqualTo(userRepository.findByEmail(ADMIN).orElseThrow().getId());
        assertThat(entry.getReason()).isEqualTo("Bom hàng nhiều lần");

        // Duplicate via another phone format is rejected and does not insert a second row
        long countBeforeDup = blacklistRepository.count();
        HttpResponse<String> dup = postAs(ADMIN, "/admin/cod-blacklist",
                "phone=" + enc("098 877 7666") + "&address=&reason=" + enc("Trùng lặp"), true);
        assertThat(dup.statusCode()).isEqualTo(200);
        assertThat(dup.body()).contains("đã tồn tại");
        assertThat(blacklistRepository.count()).isEqualTo(countBeforeDup);

        // Search finds entry
        HttpResponse<String> searchPage = getAs(ADMIN, "/admin/cod-blacklist?q=" + enc("0988777666"));
        assertThat(searchPage.statusCode()).isEqualTo(200);
        assertThat(searchPage.body()).contains(canonicalPhone, "Bom hàng nhiều lần");

        // Customer COD checkout is now blocked; ONLINE remains allowed
        data.isolate(SERUM, WH_HCM, 10);
        long line = line(ALICE, SERUM, 1, true);
        assertThatThrownBy(() -> checkout.placeOrder(ALICE,
                new PlaceOrderRequest(List.of(line), FulfillmentType.DELIVERY, PaymentMethod.COD,
                        "Người Nhận", "0988777666", ADDRESS, null, null, null)))
                .isInstanceOfSatisfying(BadRequestException.class, ex ->
                        assertThat(ex.getField()).isEqualTo("paymentMethod"));

        CheckoutResultResponse online = checkout.placeOrder(ALICE,
                new PlaceOrderRequest(List.of(line), FulfillmentType.DELIVERY, PaymentMethod.ONLINE,
                        "Người Nhận", "0988777666", ADDRESS, null, null, null));
        assertThat(online.orders()).hasSize(1);

        // Remove entry -> COD checkout allowed again
        HttpResponse<String> removed = postAs(ADMIN, "/admin/cod-blacklist/" + entry.getId() + "/delete", "", true);
        assertThat(removed.statusCode()).isEqualTo(302);
        assertThat(blacklistRepository.findExact(canonicalPhone, null)).isEmpty();

        long line2 = line(ALICE, SERUM, 1, true);
        CheckoutResultResponse codAfterRemove = checkout.placeOrder(ALICE,
                new PlaceOrderRequest(List.of(line2), FulfillmentType.DELIVERY, PaymentMethod.COD,
                        "Người Nhận", "0988777666", ADDRESS, null, null, null));
        assertThat(codAfterRemove.orders()).hasSize(1);
    }

    @Test
    @DisplayName("D1b-H3 admin creates blacklist entry from an existing order id and blocks matching COD checkout")
    void adminCreatesFromOrderAndBlocksMatchingCheckout() throws Exception {
        data.isolate(SERUM, WH_HCM, 10);
        long line = line(ALICE, SERUM, 1, true);
        CheckoutResultResponse placed = checkout.placeOrder(ALICE,
                new PlaceOrderRequest(List.of(line), FulfillmentType.DELIVERY, PaymentMethod.COD,
                        "Người Nhận", "0977111222", ADDRESS, null, null, null));
        long orderId = placed.orders().getFirst().orderId();
        String expectedHash = codPolicyService.addressHash(placed.orders().getFirst().shippingAddress());

        HttpResponse<String> created = postAs(ADMIN, "/admin/cod-blacklist/from-order",
                "orderId=" + orderId + "&scope=BOTH&reason=" + enc("Bom đơn #" + orderId), true);
        assertThat(created.statusCode()).isEqualTo(302);

        CodBlacklist entry = blacklistRepository.findExact("0977111222", expectedHash).orElseThrow();
        assertThat(entry.getCreatedBy().getId()).isEqualTo(userRepository.findByEmail(ADMIN).orElseThrow().getId());

        long nextLine = line(ALICE, SERUM, 1, true);
        CheckoutPreviewResponse blockedPreview = checkout.preview(ALICE, List.of(nextLine), FulfillmentType.DELIVERY,
                PaymentMethod.COD, null, ADDRESS);
        assertThat(blockedPreview).isNotNull();

        assertThatThrownBy(() -> checkout.placeOrder(ALICE,
                new PlaceOrderRequest(List.of(nextLine), FulfillmentType.DELIVERY, PaymentMethod.COD,
                        "Người Nhận", "+84 977 111 222", ADDRESS, null, null, null)))
                .isInstanceOfSatisfying(BadRequestException.class, ex ->
                        assertThat(ex.getField()).isEqualTo("paymentMethod"));
    }
}
