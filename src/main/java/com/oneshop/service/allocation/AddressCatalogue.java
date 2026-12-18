package com.oneshop.service.allocation;

import com.oneshop.entity.AddressCodes;
import com.oneshop.exception.BadRequestException;
import org.springframework.core.io.ClassPathResource;
import org.springframework.stereotype.Component;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.LinkedHashMap;
import java.util.Map;

/** Three-level snapshot from https://provinces.open-api.vn/api/v1/?depth=3, padded GSO codes. */
@Component
public class AddressCatalogue {
    private final Map<String, String> provinces = new LinkedHashMap<>();
    private final Map<String, String> normalizedProvinces = new LinkedHashMap<>();
    private final Map<String, Map<String, String>> children = new LinkedHashMap<>();

    public AddressCatalogue() throws IOException {
        String province = null;
        String district = null;
        for (String line : new ClassPathResource("vietnam-addresses.tsv")
                .getContentAsString(StandardCharsets.UTF_8).lines().toList()) {
            String[] fields = line.split("\t", 2);
            String code = fields[0];
            switch (code.length()) {
                case 2 -> {
                    provinces.put(province = code, fields[1]);
                    normalizedProvinces.put(code, normalize(fields[1]));
                }
                case 3 -> children.get(province).put(district = code, fields[1]);
                case 5 -> children.get(district).put(code, fields[1]);
                default -> throw new IOException("Invalid address catalogue code: " + code);
            }
            if (code.length() < 5) children.put(code, new LinkedHashMap<>());
        }
    }

    public Map<String, String> provinces() { return provinces; }

    public Map<String, String> children(String code) {
        return children.getOrDefault(code, Map.of());
    }

    public String region(String province) {
        // Before a destination is chosen, estimate from the warehouse's home region.
        if (province == null || province.isBlank()) return "SOUTH";
        if (!provinces.containsKey(province)) throw invalid();
        int code = Integer.parseInt(province);
        return code < 38 ? "NORTH" : code < 70 ? "CENTRAL" : "SOUTH";
    }

    /**
     * Region of the province named in a formatted/typed delivery address. Prefers matching comma-separated tail
     * segments (so a street or ward named after another province cannot override the province part), then falls back
     * to full-text search; unknown addresses fall back to the same SOUTH default as {@link #region(String)}.
     */
    public String regionFromAddress(String address) {
        if (address == null || address.isBlank()) return region(null);
        String[] segments = address.split(",");
        for (int i = segments.length - 1; i >= 0; i--) {
            String match = bestProvinceCode(normalize(segments[i]));
            if (match != null) return region(match);
        }
        return region(bestProvinceCode(normalize(address)));
    }

    private String bestProvinceCode(String normalizedText) {
        if (normalizedText.isEmpty()) return null;
        String padded = " " + normalizedText + " ";
        String bestCode = null;
        int bestLength = 0;
        for (Map.Entry<String, String> province : normalizedProvinces.entrySet()) {
            String name = province.getValue();
            if (name.length() > bestLength && padded.contains(" " + name + " ")) {
                bestCode = province.getKey();
                bestLength = name.length();
            }
        }
        return bestCode;
    }

    private static String normalize(String text) {
        // Normalizer.Form.NFD leaves Vietnamese d-stroke (đ/Đ) intact, so map it before stripping combining marks.
        String base = text.replace('\u0111', 'd').replace('\u0110', 'D')
                .toLowerCase(java.util.Locale.ROOT);
        String stripped = java.text.Normalizer.normalize(base, java.text.Normalizer.Form.NFD)
                .replaceAll("\\p{M}", "");
        stripped = stripped.replaceFirst("(?iu)^\\s*(?:thanh\\s+pho|tinh|tp\\.)\\s*|^\\s*tp\\s+", "");
        return stripped.replaceAll("[^\\p{L}\\p{N}]+", " ").trim();
    }

    public boolean matches(String province, String storeCity) {
        String name = provinces.get(province);
        return name != null && storeCity != null && city(name).equalsIgnoreCase(city(storeCity));
    }

    private String city(String text) {
        return text.trim().replaceFirst("(?iu)^(thành phố|tỉnh|tp\\.?)\\s*", "");
    }

    public String format(String street, AddressCodes codes) {
        if (codes == null || !provinces.containsKey(codes.provinceCode())
                || !children(codes.provinceCode()).containsKey(codes.districtCode())
                || !children(codes.districtCode()).containsKey(codes.wardCode())) throw invalid();
        String full = String.join(", ", street.trim(), children(codes.districtCode()).get(codes.wardCode()),
                children(codes.provinceCode()).get(codes.districtCode()), provinces.get(codes.provinceCode()));
        if (full.length() > 500) throw new BadRequestException("shippingAddress", "Địa chỉ tối đa 500 ký tự.");
        return full;
    }

    private BadRequestException invalid() {
        return new BadRequestException("provinceCode", "Vui lòng chọn đúng tỉnh/thành, quận/huyện và phường/xã.");
    }
}
