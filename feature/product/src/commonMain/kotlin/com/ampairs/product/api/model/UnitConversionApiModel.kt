package com.ampairs.product.api.model

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

/** 1 base unit is [multiplier] derived units, for the product [entityId]. */
@Serializable
data class UnitConversionApiModel(
    @SerialName("uid") val uid: String,
    @SerialName("entity_id") val entityId: String,
    @SerialName("base_unit_id") val baseUnitId: String,
    @SerialName("derived_unit_id") val derivedUnitId: String,
    @SerialName("multiplier") val multiplier: Double,
    @SerialName("active") val active: Boolean = true,
)
