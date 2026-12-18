package com.oneshop.entity;

import jakarta.persistence.Column;
import jakarta.persistence.Embeddable;

@Embeddable
public record AddressCodes(@Column(name = "province_code", length = 2) String provinceCode,
                           @Column(name = "district_code", length = 3) String districtCode,
                           @Column(name = "ward_code", length = 5) String wardCode) {
}
