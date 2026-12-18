package com.oneshop.service.allocation;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.NullAndEmptySource;
import org.junit.jupiter.params.provider.ValueSource;

import java.io.IOException;

import static org.assertj.core.api.Assertions.assertThat;

class AddressCatalogueTest {

    private final AddressCatalogue catalogue;

    AddressCatalogueTest() throws IOException {
        this.catalogue = new AddressCatalogue();
    }

    @ParameterizedTest
    @CsvSource({
            "Da Nang, CENTRAL",
            "Dak Lak, CENTRAL",
            "Dak Nong, CENTRAL",
            "Lam Dong, CENTRAL",
            "Binh Dinh, CENTRAL",
            "Dien Bien, NORTH",
            "Nam Dinh, NORTH",
            "Hai Duong, NORTH",
            "Dong Nai, SOUTH",
            "Dong Thap, SOUTH",
            "'123 Le Loi, Hai Chau, Da Nang', CENTRAL",
            "'Thon 3, Ea Kao, Buon Ma Thuot, Dak Lak', CENTRAL",
            "'12 Vo Nguyen Giap, Dien Bien Phu, Dien Bien', NORTH",
            "'10 Hung Vuong, Da Lat, Lam Dong', CENTRAL",
            "'55 Pham Van Thuan, Bien Hoa, Dong Nai', SOUTH",
            "'Tp.Đà Nẵng', CENTRAL",
            "'Thành phố Đà Nẵng', CENTRAL",
            "'Tỉnh Đắk Lắk', CENTRAL",
            "'Tỉnh Điện Biên', NORTH"
    })
    void unaccentedAndDStrokeAddressesMapToExpectedRegion(String address, String expectedRegion) {
        assertThat(catalogue.regionFromAddress(address)).isEqualTo(expectedRegion);
    }

    @ParameterizedTest
    @CsvSource({
            "'123 Đường Bình Dương, Phường Hòa Cường, Quận Hải Châu, Thành phố Đà Nẵng', CENTRAL",
            "'12 Đường Hà Nội, Phường Vĩnh Ninh, Thành phố Huế', CENTRAL",
            "'55 Đường Hồ Chí Minh, Quận Đống Đa, TP. Hà Nội', NORTH",
            "'12 Phố Huế, Quận Hai Bà Trưng, Thành phố Hà Nội', NORTH",
            "'123 Đường Thái Nguyên, TP. Nha Trang, Tỉnh Khánh Hòa, Việt Nam', CENTRAL",
            "'123 Đường Bình Dương, TP. Đà Nẵng,', CENTRAL",
            "'12 Đường Điện Biên Phủ, Phường 15, Quận Bình Thạnh, TP. Hồ Chí Minh', SOUTH"
    })
    void tailProvinceSegmentWinsOverStreetOrWardContainingAnotherProvince(String address, String expectedRegion) {
        assertThat(catalogue.regionFromAddress(address)).isEqualTo(expectedRegion);
    }

    @ParameterizedTest
    @CsvSource({
            "'100 Le Loi Hai Chau Da Nang', CENTRAL",
            "'123 Đường Hà Nội, Phường X, Quận Y', NORTH",
            "'123 Đường A, Tỉnh Bà Rịa, Vũng Tàu', SOUTH"
    })
    void fallsBackToFullTextSearchWhenTailSegmentsHaveNoProvinceMatch(String address, String expectedRegion) {
        assertThat(catalogue.regionFromAddress(address)).isEqualTo(expectedRegion);
    }

    @ParameterizedTest
    @NullAndEmptySource
    @ValueSource(strings = {
            "   ",
            "Unknown Street, Somewhere",
            "12 Thụy Khuê, Tây Hồ",
            "Phường Cổ Nhuế 1, Bắc Từ Liêm"
    })
    void unknownOrNonMatchingAddressesDefaultToSouthWithoutSubstringFalsePositives(String address) {
        assertThat(catalogue.regionFromAddress(address)).isEqualTo("SOUTH");
    }

    @Test
    void regionFromAddressHandlesFormattedCatalogueOutput() {
        String formatted = catalogue.format("12 Đường Hà Nội", new com.oneshop.entity.AddressCodes("48", "495", "20260"));
        assertThat(catalogue.regionFromAddress(formatted)).isEqualTo("CENTRAL");
    }
}
