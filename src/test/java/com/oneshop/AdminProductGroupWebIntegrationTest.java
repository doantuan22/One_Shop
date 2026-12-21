package com.oneshop;

import com.oneshop.service.ProductService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIf;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.context.WebApplicationContext;
import org.springframework.web.util.HtmlUtils;

import java.util.List;
import java.util.Map;

import static org.hamcrest.Matchers.containsString;
import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.*;
import static org.springframework.security.test.web.servlet.setup.SecurityMockMvcConfigurers.springSecurity;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

@SpringBootTest(properties = "app.jwt.secret=test-only-secret-test-only-secret-1234567890")
@ActiveProfiles("test")
@EnabledIf("com.oneshop.DatabaseFoundationIntegrationTest#databaseConfigured")
@Transactional
class AdminProductGroupWebIntegrationTest {
    private static final String ROOT = "/admin/product-groups";
    @Autowired WebApplicationContext context;
    @Autowired JdbcTemplate jdbc;
    @Autowired ProductService catalog;
    private MockMvc mvc;
    private String path;

    @BeforeEach
    void setup() {
        mvc = MockMvcBuilders.webAppContextSetup(context).apply(springSecurity())
                .defaultRequest(get("/").with(user("admin").roles("ADMIN"))).build();
        path = ROOT + "/" + ProductGroupFixtures.group(jdbc, "Dòng thử nghiệm",
                List.of("Loại"), Map.of(21L, List.of("Original")));
    }

    @Test
    void adminPagesRenderCurrentNamesSkuLinksAndCsrf() throws Exception {
        mvc.perform(get(ROOT)).andExpect(status().isOk()).andExpect(content().string(containsString(path + "/edit")));
        mvc.perform(get(ROOT + "/new")).andExpect(status().isOk()).andExpect(content().string(containsString("_csrf")));
        mvc.perform(get(path + "/edit").param("candidateId", "22")).andExpect(status().isOk())
                .andExpect(content().string(containsString("value=\"" + catalog.getProductForAdmin(22L).name() + "\"")))
                .andExpect(content().string(containsString("value=\"" + catalog.getProductForAdmin(21L).name() + "\"")))
                .andExpect(content().string(containsString(path + "/attach")))
                .andExpect(content().string(containsString("data-confirm")))
                .andExpect(content().string(containsString("/admin/products/21/edit")));
        mvc.perform(get("/admin/products").param("q", catalog.getProductForAdmin(21L).sku()))
                .andExpect(content().string(containsString(path + "/edit")));
        mvc.perform(get("/admin/products/21/edit")).andExpect(content().string(containsString(path + "/edit")))
                .andExpect(content().string(containsString("type=\"hidden\" name=\"categoryId\"")))
                .andExpect(content().string(containsString("type=\"hidden\" name=\"brandId\"")));
    }

    @Test
    void customerStaffAndMissingCsrfForbidden() throws Exception {
        for (String role : List.of("CUSTOMER", "STORE_STAFF", "WAREHOUSE_STAFF")) {
            mvc.perform(get(ROOT).with(user("other").roles(role))).andExpect(status().isForbidden());
            mvc.perform(post(path + "/dissolve").with(user("other").roles(role)).with(csrf()))
                    .andExpect(status().isForbidden());
        }
        mvc.perform(post(path + "/dissolve")).andExpect(status().isForbidden());
        mvc.perform(post(path + "/options").with(csrf()).param("name", "Màu").param("displayType", "COLOR")
                        .param("initialValue", "Đỏ").param("sortOrder", "1"))
                .andExpect(redirectedUrl(path + "/edit?success=saved"));
    }

    @Test
    void attachWithSeveralOptionsThenDetach() throws Exception {
        String optionId = jdbc.queryForObject("select option_id from product_variant_values where product_id=21", String.class);
        mvc.perform(post(path + "/values").with(csrf()).param("optionId", optionId).param("label", "Aloe"))
                .andExpect(redirectedUrl(path + "/edit?success=saved"));
        mvc.perform(post(path + "/options").with(csrf()).param("name", "Cỡ").param("displayType", "TEXT")
                        .param("initialValue", "5ml"))
                .andExpect(redirectedUrl(path + "/edit?success=saved"));
        String aloe = jdbc.queryForObject("select value_id from product_option_values where option_id=? and label='Aloe'",
                String.class, optionId);
        String size = jdbc.queryForObject("select value_id from product_variant_values where product_id=21 and option_id<>?",
                String.class, optionId);
        mvc.perform(post(path + "/attach").with(csrf()).param("productId", "22").param("name", "Bản mới")
                        .param("valueIds", aloe, size))
                .andExpect(redirectedUrl(path + "/edit?success=saved"));
        assertThat(catalog.getProductForAdmin(22L).variantLabel()).isEqualTo("Aloe / 5ml");
        mvc.perform(post(path + "/detach").with(csrf()).param("productId", "22"))
                .andExpect(redirectedUrl(path + "/edit?success=saved"));
        assertThat(catalog.getProductForAdmin(22L).groupId()).isNull();
    }

    @Test
    void validationKeepsInputOnCorrectForm() throws Exception {
        mvc.perform(post(path + "/options").with(csrf()).param("name", "Dung tích").param("displayType", "TEXT"))
                .andExpect(status().isOk()).andExpect(content().string(containsString("Giá trị ban đầu không được")))
                .andExpect(content().string(containsString("value=\"Dung tích\"")));
        String value = jdbc.queryForObject("select value_id from product_variant_values where product_id=21", String.class);
        mvc.perform(post(path + "/create").with(csrf()).param("name", "Tên mới").param("sku", "SKU-TEST")
                        .param("valueIds", value).param("price", "123").param("status", "HIDDEN"))
                .andExpect(status().isOk()).andExpect(content().string(containsString("Tổ hợp phân loại")))
                .andExpect(content().string(containsString("value=\"SKU-TEST\"")))
                .andExpect(content().string(containsString("value=\"Tên mới\"")));
        mvc.perform(post(ROOT).with(csrf()).param("name", " ").param("description", "Giữ mô tả"))
                .andExpect(status().isOk()).andExpect(content().string(containsString("Tên dòng sản phẩm không được")))
                .andExpect(result -> assertThat(HtmlUtils.htmlUnescape(result.getResponse().getContentAsString()))
                        .contains("Giữ mô tả"));
    }
}
