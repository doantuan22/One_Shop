package com.oneshop;

import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;

import static org.assertj.core.api.Assertions.assertThat;

/** Fast, database-free regression checks for the single-source customer checkout controls and templates. */
class CheckoutTemplateContractTest {

    private static final Path CHECKOUT_TEMPLATE = Path.of("src/main/resources/templates/checkout/index.html");
    private static final Path RESULT_TEMPLATE = Path.of("src/main/resources/templates/checkout/result.html");
    private static final Path CART_TEMPLATE = Path.of("src/main/resources/templates/cart/index.html");

    @Test
    void checkoutTemplateIsSingleSourceWithoutCodSplitConsentControls() throws Exception {
        String html = Files.readString(CHECKOUT_TEMPLATE, StandardCharsets.UTF_8);

        assertThat(html).contains("th:disabled=\"${preview.plan == null}\"");
        assertThat(html).doesNotContain("splitConsentRequired", "splitCodConsent", "os-order-split-amounts",
                "id=\"cod-split\"", "id=\"split-note\"");

        String resultHtml = Files.readString(RESULT_TEMPLATE, StandardCharsets.UTF_8);
        assertThat(resultHtml).doesNotContain("id=\"checkout-note-split\"");

        String cartHtml = Files.readString(CART_TEMPLATE, StandardCharsets.UTF_8);
        assertThat(cartHtml).contains("id=\"single-source-note\"");
    }

    @Test
    void changingAnAllocationChoiceRefreshesPreviewWithGetAndCannotAccidentallyOrderByEnter() throws Exception {
        String html = Files.readString(CHECKOUT_TEMPLATE, StandardCharsets.UTF_8);

        assertThat(html).contains("type=\"button\" class=\"btn btn-outline-secondary btn-sm\"");
        assertThat(html).contains("refreshButton.addEventListener(\"click\", refreshPreview)");
        assertThat(html).contains("form.getAttribute(\"data-refresh-url\") + \"?\" + params.toString()");
        assertThat(html).contains("isValidPlan = Boolean(checkoutPlan && checkoutPlan.value)");
        assertThat(html).contains("event.submitter.id === \"refresh-plan\"");
    }

    @Test
    void finalOrderSubmissionHasVisibleSingleSubmitFeedbackAndAStockFailureAlert() throws Exception {
        String html = Files.readString(CHECKOUT_TEMPLATE, StandardCharsets.UTF_8);

        assertThat(html).contains("id=\"checkout-error\"", "role=\"alert\"");
        assertThat(html).contains("id=\"checkout-submitting\"", "aria-live=\"polite\"");
        assertThat(html).contains("submit.disabled = true");
        assertThat(html).contains("submit.setAttribute(\"aria-busy\", \"true\")");
    }

    @Test
    void onlinePaymentIsClearlyIdentifiedAsSimulatedBeforeTheCustomerChoosesIt() throws Exception {
        String checkout = Files.readString(CHECKOUT_TEMPLATE, StandardCharsets.UTF_8);
        String result = Files.readString(RESULT_TEMPLATE, StandardCharsets.UTF_8);

        assertThat(checkout).contains("Thanh toán trực tuyến");
        assertThat(result).contains("Tiến hành thanh toán trực tuyến");
    }

    @Test
    void codOtpBoxPostsToTheJsonEndpointsWithHiddenFormValuesAndPhoneChangesRefreshPreview() throws Exception {
        String checkout = Files.readString(CHECKOUT_TEMPLATE, StandardCharsets.UTF_8);

        assertThat(checkout).contains("id=\"cod-otp-box\"", "/checkout/cod-otp", "/checkout/cod-otp/verify",
                "id=\"cod-otp-idempotency-key\"", "id=\"cod-otp-receiver-phone\"", "id=\"cod-otp-csrf\"",
                "id=\"cod-otp-send\"", "id=\"cod-otp-code\"", "id=\"cod-otp-verify\"",
                "preview.codDecision.name() == 'OTP_REQUIRED'");
        assertThat(checkout).contains("id=\"receiverPhone\" name=\"receiverPhone\" class=\"form-control-pro os-refresh\"");
        assertThat(checkout).contains("var otpCsrf = el(\"cod-otp-csrf\")");
    }

    @Test
    void expressOptionShowsWhenAvailableWithFeeEtaAndDeliveryModeHiddenField() throws Exception {
        String checkout = Files.readString(CHECKOUT_TEMPLATE, StandardCharsets.UTF_8);

        assertThat(checkout).contains("name=\"deliveryMode\"", "id=\"express-delivery-options\"",
                "value=\"EXPRESS_2H\"", "preview.expressAvailable", "preview.expressFee", "preview.expressEta");
    }

    @Test
    void codOtpActionsAreDisabledWhileAPreviewRefreshReplacesTheIdempotencyKey() throws Exception {
        String checkout = Files.readString(CHECKOUT_TEMPLATE, StandardCharsets.UTF_8);

        assertThat(checkout).contains(
                "var previewRefreshPending = false;",
                "function setOtpActionsDisabled(disabled)",
                "if (send.disabled || previewRefreshPending) return;",
                "if (verify.disabled || previewRefreshPending) return;");
        int refresh = checkout.indexOf("function refreshPreview(");
        int changeListener = checkout.indexOf("form.addEventListener(\"change\"", refresh);
        String refreshBody = checkout.substring(refresh, changeListener);
        assertThat(refreshBody).contains("previewRefreshPending = true;", "setOtpActionsDisabled(true);");
        assertThat(checkout).contains("previewRefreshPending = false;", "setOtpActionsDisabled(false);");
    }
}
