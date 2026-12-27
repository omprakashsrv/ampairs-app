package com.ampairs.business.domain

import kotlinx.serialization.EncodeDefault
import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

/**
 * Domain representation of business profile information.
 */
@Serializable
data class Business(
    @SerialName("uid")
    val id: String = "",
    @SerialName("seq_id")
    val seqId: String? = null,
    val name: String = "",
    @SerialName("business_type")
    val businessType: BusinessType = BusinessType.RETAIL,
    val description: String? = null,
    @SerialName("owner_name")
    val ownerName: String? = null,
    @SerialName("address_line1")
    val addressLine1: String? = null,
    @SerialName("address_line2")
    val addressLine2: String? = null,
    val city: String? = null,
    val state: String? = null,
    @SerialName("postal_code")
    val postalCode: String? = null,
    val country: String? = null,
    val latitude: Double? = null,
    val longitude: Double? = null,
    val phone: String? = null,
    val email: String? = null,
    val website: String? = null,
    val timezone: String = "UTC",
    val currency: String = "INR",
    val language: String = "en",
    @SerialName("date_format")
    val dateFormat: String = "DD-MM-YYYY",
    @SerialName("time_format")
    val timeFormat: String = "12H",
    @SerialName("opening_hours")
    val openingHours: String? = null,
    @SerialName("closing_hours")
    val closingHours: String? = null,
    @SerialName("operating_days")
    val operatingDays: List<String> = emptyList(),
    val active: Boolean = true,
    @SerialName("custom_attributes")
    val customAttributes: Map<String, String>? = null,
    // Logo fields - returned from server after upload/delete
    @SerialName("logo_url")
    val logoUrl: String? = null,
    @SerialName("logo_thumbnail_url")
    val logoThumbnailUrl: String? = null,
    @SerialName("created_at")
    val createdAt: String? = null,
    @SerialName("updated_at")
    val updatedAt: String? = null,
    @SerialName("created_by")
    val createdBy: String? = null,
    @SerialName("updated_by")
    val updatedBy: String? = null
)

/**
 * Payload used for create/update requests.
 * Excludes immutable audit fields.
 */
@Serializable
@OptIn(ExperimentalSerializationApi::class)
data class BusinessPayload(
    val name: String,
    @SerialName("business_type")
    val businessType: BusinessType,
    val description: String? = null,
    @SerialName("owner_name")
    val ownerName: String? = null,
    @SerialName("address_line1")
    val addressLine1: String? = null,
    @SerialName("address_line2")
    val addressLine2: String? = null,
    val city: String? = null,
    val state: String? = null,
    @SerialName("postal_code")
    val postalCode: String? = null,
    val country: String? = null,
    val latitude: Double? = null,
    val longitude: Double? = null,
    val phone: String? = null,
    val email: String? = null,
    val website: String? = null,
    @EncodeDefault val timezone: String = "UTC",
    @EncodeDefault val currency: String = "INR",
    @EncodeDefault val language: String = "en",
    @EncodeDefault @SerialName("date_format") val dateFormat: String = "DD-MM-YYYY",
    @EncodeDefault @SerialName("time_format") val timeFormat: String = "12H",
    @SerialName("opening_hours")
    val openingHours: String? = null,
    @SerialName("closing_hours")
    val closingHours: String? = null,
    @EncodeDefault @SerialName("operating_days") val operatingDays: List<String> = emptyList(),
    @EncodeDefault val active: Boolean = true,
    @SerialName("custom_attributes")
    val customAttributes: Map<String, String>? = null,
    /** JSON names of the fields to empty; an update leaves a merely missing field as it was. */
    @SerialName("clear_fields")
    val clearFields: List<String> = emptyList(),
)

/** The whole profile as an update: every empty optional field is listed as cleared. */
fun Business.toPayload(): BusinessPayload = BusinessPayload(
    name = name,
    businessType = businessType,
    description = description,
    ownerName = ownerName,
    addressLine1 = addressLine1,
    addressLine2 = addressLine2,
    city = city,
    state = state,
    postalCode = postalCode,
    country = country,
    latitude = latitude,
    longitude = longitude,
    phone = phone,
    email = email,
    website = website,
    timezone = timezone,
    currency = currency,
    language = language,
    dateFormat = dateFormat,
    timeFormat = timeFormat,
    openingHours = openingHours,
    closingHours = closingHours,
    operatingDays = operatingDays,
    active = active,
    customAttributes = customAttributes,
    clearFields = listOf(
        "description" to description,
        "owner_name" to ownerName,
        "address_line1" to addressLine1,
        "address_line2" to addressLine2,
        "city" to city,
        "state" to state,
        "postal_code" to postalCode,
        "country" to country,
        "latitude" to latitude,
        "longitude" to longitude,
        "phone" to phone,
        "email" to email,
        "website" to website,
        "custom_attributes" to customAttributes,
        "opening_hours" to openingHours,
        "closing_hours" to closingHours,
    ).filter { (_, value) -> value == null }.map { (name, _) -> name },
)
