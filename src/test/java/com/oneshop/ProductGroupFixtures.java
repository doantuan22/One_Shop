package com.oneshop;

import org.springframework.jdbc.core.JdbcTemplate;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Groups products of the test fixture into a product line with plain SQL. Call it inside the rolled back test
 * transaction, before the products are loaded through JPA (or clear the EntityManager afterwards).
 */
final class ProductGroupFixtures {

    private ProductGroupFixtures() {
    }

    /**
     * @param options  option names in display order
     * @param variants product id to its labels, one per option; label order of first appearance is the display order
     */
    static long group(JdbcTemplate jdbc, String name, List<String> options, Map<Long, List<String>> variants) {
        Long first = variants.keySet().iterator().next();
        jdbc.update("insert into product_groups (category_id, brand_id, name) select category_id, brand_id, ? from products where product_id = ?", name, first);
        long groupId = lastId(jdbc);
        List<Long> optionIds = new ArrayList<>();
        List<Map<String, Long>> values = new ArrayList<>();
        for (int i = 0; i < options.size(); i++) {
            jdbc.update("insert into product_options (group_id, name, sort_order) values (?, ?, ?)", groupId, options.get(i), i);
            optionIds.add(lastId(jdbc));
            values.add(new LinkedHashMap<>());
        }
        variants.forEach((productId, labels) -> {
            List<String> key = new ArrayList<>();
            for (int i = 0; i < options.size(); i++) {
                String label = labels.get(i);
                Map<String, Long> known = values.get(i);
                if (!known.containsKey(label)) {
                    jdbc.update("insert into product_option_values (option_id, label, sort_order) values (?, ?, ?)",
                            optionIds.get(i), label, known.size());
                    known.put(label, lastId(jdbc));
                }
                jdbc.update("insert into product_variant_values (product_id, option_id, value_id) values (?, ?, ?)",
                        productId, optionIds.get(i), known.get(label));
                key.add(String.valueOf(known.get(label)));
            }
            jdbc.update("update products set group_id = ?, variant_key = ?, variant_label = ? where product_id = ?",
                    groupId, String.join("-", key), String.join(" / ", labels), productId);
        });
        return groupId;
    }

    private static long lastId(JdbcTemplate jdbc) {
        return jdbc.queryForObject("select last_insert_id()", Long.class);
    }
}
