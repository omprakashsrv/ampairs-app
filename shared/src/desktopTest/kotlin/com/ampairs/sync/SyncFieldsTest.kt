package com.ampairs.sync

import com.ampairs.analytics.data.api.DemandForecastResponse
import com.ampairs.customer.domain.Customer
import com.ampairs.customer.domain.CustomerGroup
import com.ampairs.customer.domain.CustomerType
import com.ampairs.ecom.api.model.ProductSyncPage
import com.ampairs.form.data.api.FormSchemaPushRequest
import com.ampairs.form.domain.FormSchema
import com.ampairs.inventory.domain.InventoryItem
import com.ampairs.inventory.domain.InventoryMovement
import com.ampairs.invoice.api.model.InvoiceApiModel
import com.ampairs.notification.domain.model.AppNotification
import com.ampairs.order.api.model.OrderApiModel
import com.ampairs.payment.data.api.AdjustmentVoucherApiModel
import com.ampairs.payment.data.api.LedgerEntryApiModel
import com.ampairs.payment.data.api.PartyBalanceApiModel
import com.ampairs.payment.data.api.PaymentAllocationApiModel
import com.ampairs.payment.data.api.PaymentVoucherApiModel
import com.ampairs.pricing.data.api.PriceListItemPush
import com.ampairs.pricing.data.api.PriceListItemResponse
import com.ampairs.pricing.domain.model.GeoZone
import com.ampairs.pricing.domain.model.Offer
import com.ampairs.pricing.domain.model.PriceList
import com.ampairs.printing.data.api.TemplateDto
import com.ampairs.product.api.model.ProductApiModel
import com.ampairs.product.api.model.ProductGroupApiModel
import com.ampairs.product.api.model.ProductStandardCostApiModel
import com.ampairs.purchase.api.model.PurchaseApiModel
import com.ampairs.sequence.domain.model.SequenceDefinition
import com.ampairs.store.domain.model.StoreSetting
import com.ampairs.supplier.domain.Supplier
import com.ampairs.unit.domain.model.Unit as MeasureUnit
import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.KSerializer
import kotlinx.serialization.descriptors.PolymorphicKind
import kotlinx.serialization.descriptors.PrimitiveKind
import kotlinx.serialization.descriptors.SerialDescriptor
import kotlinx.serialization.descriptors.SerialKind
import kotlinx.serialization.descriptors.StructureKind
import kotlinx.serialization.descriptors.elementNames
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.serializer
import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * Compares every model the app syncs with the backend's recorded contract (`contracts/sync.json`, a copy
 * of the backend's own file), field by field. See `docs/sync-contract-test.md`.
 */
class SyncFieldsTest {

    private val resources = File("src/desktopTest/resources/contracts")
    private val contract = Json.parseToJsonElement(File(resources, "sync.json").readText()).jsonObject

    @Test
    fun everySyncEndpointHasItsAppModelHere() {
        val covered = APP_MODELS.flatMap { listOfNotNull("GET ${it.path}", it.push?.let { _ -> "POST ${it.path}" }) }
        assertEquals(
            contract.getValue("endpoints").jsonObject.keys.sorted(),
            (covered + NOT_SYNCED_BY_THE_APP).sorted(),
            "Add the new endpoint to APP_MODELS, or to NOT_SYNCED_BY_THE_APP",
        )
    }

    @Test
    fun appAndServerAgreeOnEveryField() {
        val known = File(resources, "known-differences.txt")
        val actual = differences(contract, APP_MODELS)
        if (System.getProperty("updateSyncDifferences") != null) known.writeText(actual.joinToString("\n", postfix = "\n"))
        val expected = known.readLines().filter { it.isNotBlank() }

        val new = actual - expected.toSet()
        val gone = expected - actual.toSet()
        assertTrue(new.isEmpty() && gone.isEmpty(), buildString {
            if (new.isNotEmpty()) appendLine("The app and the server disagree on:\n  ${new.joinToString("\n  ")}")
            if (gone.isNotEmpty()) appendLine("Fixed, so remove from known-differences.txt:\n  ${gone.joinToString("\n  ")}")
            append("See docs/sync-contract-test.md")
        })
    }
}

/** What the app reads from (`GET`) and writes to (`POST`) one `/sync` path. */
internal class AppModel(
    val path: String,
    val pull: KSerializer<*>,
    val push: KSerializer<*>?,
    /** As passed to `httpClient(...)` by the API class: false leaves out fields that have their default value. */
    val sendDefaults: Boolean,
)

private inline fun <reified T> model(path: String, sendDefaults: Boolean = false) =
    AppModel(path, serializer<T>(), serializer<T>(), sendDefaults)

private inline fun <reified Pull, reified Push> models(path: String) =
    AppModel(path, serializer<Pull>(), serializer<Push>(), sendDefaults = false)

private inline fun <reified T> pullOnly(path: String) = AppModel(path, serializer<T>(), null, sendDefaults = false)

private val APP_MODELS = listOf(
    pullOnly<DemandForecastResponse>("/analytics/v1/forecasts/sync"),
    model<Customer>("/customer/v1/customers/sync"),
    model<CustomerGroup>("/customer/v1/groups/sync"),
    model<CustomerType>("/customer/v1/types/sync"),
    models<FormSchema, FormSchemaPushRequest>("/form/v1/config/schema/sync"),
    model<InventoryItem>("/inventory/v1/items/sync", sendDefaults = true),
    model<InventoryMovement>("/inventory/v1/transactions/sync"),
    model<InvoiceApiModel>("/invoice/v1/invoices/sync", sendDefaults = true),
    model<AppNotification>("/notification/v1/notifications/feed/sync"),
    model<OrderApiModel>("/order/v1/orders/sync", sendDefaults = true),
    model<AdjustmentVoucherApiModel>("/payment/v1/adjustments/sync", sendDefaults = true),
    model<PaymentAllocationApiModel>("/payment/v1/allocations/sync", sendDefaults = true),
    model<LedgerEntryApiModel>("/payment/v1/ledger-entries/sync", sendDefaults = true),
    model<PartyBalanceApiModel>("/payment/v1/party-balances/sync", sendDefaults = true),
    model<PaymentVoucherApiModel>("/payment/v1/vouchers/sync", sendDefaults = true),
    model<GeoZone>("/pricing/v1/geo-zones/sync"),
    model<Offer>("/pricing/v1/offers/sync"),
    models<PriceListItemResponse, PriceListItemPush>("/pricing/v1/price-lists/items/sync"),
    model<PriceList>("/pricing/v1/price-lists/sync"),
    model<TemplateDto>("/printing/v1/templates/sync"),
    model<ProductGroupApiModel>("/product/v1/products/brands/sync"),
    model<ProductGroupApiModel>("/product/v1/products/categories/sync"),
    model<ProductGroupApiModel>("/product/v1/products/groups/sync"),
    model<ProductGroupApiModel>("/product/v1/products/sub-categories/sync"),
    model<ProductApiModel>("/product/v1/products/sync"),
    model<ProductStandardCostApiModel>("/product/v1/standard-costs/sync"),
    model<PurchaseApiModel>("/purchase/v1/purchases/sync", sendDefaults = true),
    model<SequenceDefinition>("/sequence/v1/definitions/sync", sendDefaults = true),
    model<StoreSetting>("/setting/v1/settings/sync"),
    model<Supplier>("/supplier/v1/suppliers/sync"),
    model<MeasureUnit>("/unit/v1/units/sync"),
    pullOnly<ProductSyncPage>("/v1/store/{slug}/products/sync"),
)

/** A purchase receipt check with its own request, not a list of rows. */
private val NOT_SYNCED_BY_THE_APP = listOf("POST /subscription/v1/subscriptions/sync")

internal fun differences(contract: JsonObject, models: List<AppModel>): List<String> {
    val endpoints = contract.getValue("endpoints").jsonObject
    val compare = FieldComparison(contract.getValue("types").jsonObject)
    fun type(endpoint: String, side: String) =
        endpoints.getValue(endpoint).jsonObject.getValue(side).jsonPrimitive.content.removeSurrounding("[", "]")

    return models.flatMap { model ->
        val pull = "GET ${model.path}"
        val push = "POST ${model.path}"
        compare.pull(pull, model.pull.descriptor, type(pull, "response")) +
            model.push?.let { compare.push(push, it, type(push, "request"), model.sendDefaults) }.orEmpty()
    }.distinct().sorted()
}

@OptIn(ExperimentalSerializationApi::class)
private class FieldComparison(private val types: JsonObject) {

    fun pull(at: String, app: SerialDescriptor, server: String): List<String> {
        val fields = types.getValue(server).jsonObject.mapValues { it.value.jsonPrimitive.content }
        return app.elementNames.toList().flatMapIndexed { i, name ->
            val spec = fields[name] ?: return@flatMapIndexed listOf(
                "$at $name: the server never sends it" + if (app.isElementOptional(i)) "" else ", so reading fails",
            )
            val field = app.getElementDescriptor(i)
            val type = spec.removeSuffix("?")
            buildList {
                if (spec.endsWith("?") && !field.isNullable && !app.isElementOptional(i)) add("$at $name: the server can send null, so reading fails")
                addAll(types("$at $name", field, type, reading = true))
                child(field, type)?.let { (childApp, childServer) -> addAll(pull("$at $name >", childApp, childServer)) }
            }
        }
    }

    fun push(at: String, app: KSerializer<*>, server: String, sendDefaults: Boolean): List<String> =
        push(at, app.descriptor, server, sendDefaults, exampleOf(app))

    private fun push(at: String, app: SerialDescriptor, server: String, sendDefaults: Boolean, example: JsonObject): List<String> {
        val fields = types.getValue(server).jsonObject.mapValues { it.value.jsonPrimitive.content }
        val names = app.elementNames.toList()
        val sent = names.flatMapIndexed { i, name ->
            val spec = fields[name] ?: return@flatMapIndexed listOf("$at $name: the server ignores it")
            val field = app.getElementDescriptor(i)
            val type = typeOf(spec)
            // Values that are left out of the request, so the server falls back to its own default.
            val leftOut = buildList {
                if (field.isNullable) add(JsonNull)
                if (!sendDefaults && app.isElementOptional(i)) add(defaultOf(field, example.getValue(name)))
            }.distinct()
            buildList {
                for (value in leftOut) when {
                    spec.endsWith(" required") -> add("$at $name: $value is not sent, but the server requires the field")
                    !same(value, serverDefault(spec)) -> add("$at $name: $value is not sent, so the server assumes ${serverDefault(spec)}")
                }
                addAll(types("$at $name", field, type, reading = false))
                child(field, type)?.let { (childApp, childServer) ->
                    val value = example.getValue(name)
                    val childExample = (if (value is JsonArray) value.first() else value).jsonObject
                    addAll(push("$at $name >", childApp, childServer, sendDefaults, childExample))
                }
            }
        }
        val missing = (fields.keys - names.toSet()).map { name ->
            val spec = fields.getValue(name)
            if (spec.endsWith(" required")) "$at $name: the app never sends it, but the server requires it"
            else "$at $name: the app never sends it, so the server assumes ${serverDefault(spec)}"
        }
        return sent + missing
    }

    /** An instance made from required fields only, except that nested models are filled in to reach their defaults. */
    private fun exampleOf(app: KSerializer<*>): JsonObject {
        @Suppress("UNCHECKED_CAST")
        val serializer = app as KSerializer<Any>
        val json = Json { encodeDefaults = true; explicitNulls = true }
        return json.encodeToJsonElement(serializer, json.decodeFromJsonElement(serializer, exampleOf(app.descriptor))).jsonObject
    }

    private fun exampleOf(type: SerialDescriptor): JsonElement = when (nameOf(type)) {
        "object" -> JsonObject(type.elementNames.toList().withIndex()
            .filter { (i, _) -> !type.isElementOptional(i) || nameOf(type.getElementDescriptor(i)) in setOf("object", "[object]") }
            .associate { (i, name) -> name to exampleOf(type.getElementDescriptor(i)) })
        "string" -> JsonPrimitive(if ("Instant" in type.serialName) "2026-01-01T00:00:00Z" else "")
        "boolean" -> JsonPrimitive(false)
        "integer", "number" -> JsonPrimitive(0)
        else -> when (type.kind) {
            SerialKind.ENUM -> JsonPrimitive(type.getElementName(0))
            StructureKind.LIST -> JsonArray(listOf(exampleOf(type.getElementDescriptor(0))))
            else -> JsonObject(emptyMap())
        }
    }

    private fun defaultOf(field: SerialDescriptor, example: JsonElement): JsonElement = when (nameOf(field)) {
        "object" -> JsonNull
        "[object]" -> JsonArray(emptyList())
        else -> example
    }

    private fun same(a: JsonElement, b: JsonElement): Boolean {
        if (a == b || isEmpty(a) && isEmpty(b)) return true
        return a is JsonPrimitive && b is JsonPrimitive && a.doubleOrNull != null && a.doubleOrNull == b.doubleOrNull
    }

    private fun isEmpty(value: JsonElement) = when (value) {
        is JsonPrimitive -> value.contentOrNull.isNullOrEmpty()
        is JsonArray -> value.isEmpty()
        is JsonObject -> value.isEmpty()
    }

    private fun typeOf(spec: String) = spec.substringBefore(" = ").removeSuffix(" required").removeSuffix("?")

    private fun serverDefault(spec: String): JsonElement = Json.parseToJsonElement(spec.substringAfter(" = "))

    private fun types(at: String, app: SerialDescriptor, server: String, reading: Boolean): List<String> {
        val appType = nameOf(app)
        if (appType.startsWith("enum(") && server.startsWith("enum(")) {
            val (from, to) = if (reading) values(server) to values(appType) else values(appType) to values(server)
            val unknown = from - to
            return if (unknown.isEmpty()) emptyList()
            else listOf("$at: ${if (reading) "the app does not know" else "the server rejects"} ${unknown.sorted().joinToString()}")
        }
        val bothText = setOf(appType, server).all { it == "string" || it.startsWith("enum(") }
        val widened = if (reading) server == "integer" && appType == "number" else server == "number" && appType == "integer"
        val fits = appType == server || bothText || widened || appType == "any" || server == "any" ||
            appType == "object" && types.containsKey(server) ||
            appType == "[object]" && types.containsKey(server.removeSurrounding("[", "]")) ||
            appType.startsWith("{") && server.startsWith("{")
        return if (fits) emptyList() else listOf("$at: $appType in the app, $server on the server")
    }

    private fun values(enum: String) = enum.removeSurrounding("enum(", ")").split("|").toSet()

    private fun nameOf(type: SerialDescriptor): String = when (type.kind) {
        PrimitiveKind.STRING, PrimitiveKind.CHAR -> "string"
        PrimitiveKind.BOOLEAN -> "boolean"
        PrimitiveKind.FLOAT, PrimitiveKind.DOUBLE -> "number"
        is PrimitiveKind -> "integer"
        SerialKind.ENUM -> type.elementNames.joinToString("|", "enum(", ")")
        StructureKind.LIST -> "[${nameOf(type.getElementDescriptor(0))}]"
        StructureKind.MAP -> "{${nameOf(type.getElementDescriptor(1))}}"
        StructureKind.CLASS -> if (type.isInline) nameOf(type.getElementDescriptor(0)) else "object"
        is PolymorphicKind, StructureKind.OBJECT, SerialKind.CONTEXTUAL -> "any"
    }

    private fun child(app: SerialDescriptor, server: String): Pair<SerialDescriptor, String>? {
        val list = app.kind == StructureKind.LIST
        val type = if (list) app.getElementDescriptor(0) else app
        val name = if (list) server.removeSurrounding("[", "]") else server
        return if (nameOf(type) == "object" && types.containsKey(name)) type to name else null
    }
}
