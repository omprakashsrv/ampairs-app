package com.ampairs.order.db.dto

import com.ampairs.order.api.model.OrderApiModel
import com.ampairs.order.db.entity.OrderEntity
import com.ampairs.order.db.entity.OrderItemEntity
import com.ampairs.order.domain.Discount
import kotlinx.serialization.json.Json


data class Order(
    val id: String,
    val orderNumber: String,
    val orderDate: String,
    val status: String,
    val customerId: String,
    val customerName: String,
    val customerGst: String,
    val customerPhone: String?,
    val invoiceRefId: String?,
    val totalCost: Double,
    val totalTax: Double,
    val totalItems: Long,
    val totalQuantity: Double,
    val basePrice: Double,
    val taxInfo: String?,
    val billingAddress: String?,
    val shippingAddress: String?,
    val active: Boolean,
    val softDeleted: Boolean,
    val discount: List<Discount>?,
    val synced: Boolean = true,
)

fun OrderEntity.asDomainModel(): Order {
    return Order(
        id = this.id,
        orderNumber = this.order_number,
        orderDate = this.order_date,
        customerId = this.customer_id,
        invoiceRefId = this.invoice_ref_id,
        customerName = this.customer_name,
        customerGst = this.customer_gst,
        customerPhone = this.customer_phone,
        totalCost = this.total_cost,
        basePrice = this.base_price,
        totalTax = this.total_tax,
        status = this.status,
        totalItems = this.total_items,
        active = this.active == 1L,
        softDeleted = this.soft_deleted == 1L,
        totalQuantity = this.total_quantity,
        taxInfo = this.tax_info,
        shippingAddress = this.shipping_address,
        billingAddress = this.billing_address,
        discount = this.discount?.let { Json.decodeFromString(it) },
        synced = this.synced == 1L,
    )
}

fun List<OrderApiModel>.asDatabaseModel(): List<OrderEntity> {
    return map { orderApiModel ->
        OrderEntity(
            seq_id = 0,
            id = orderApiModel.id,
            order_number = orderApiModel.orderNumber,
            order_date = orderApiModel.orderDate,
            customer_id = orderApiModel.customerId,
            customer_name = orderApiModel.customerName,
            invoice_ref_id = orderApiModel.invoiceRefId,
            customer_gst = orderApiModel.customerGst,
            customer_phone = orderApiModel.customerPhone,
            seller_name = orderApiModel.sellerName,
            seller_address = orderApiModel.sellerAddress,
            seller_gst = orderApiModel.sellerGst,
            place_of_supply = orderApiModel.placeOfSupply,
            seller_place_of_supply = orderApiModel.sellerPlaceOfSupply,
            total_cost = orderApiModel.totalCost,
            base_price = orderApiModel.basePrice,
            total_tax = orderApiModel.totalTax,
            status = orderApiModel.status.name,
            total_items = orderApiModel.totalItems.toLong(),
            active = if (orderApiModel.active) 1L else 0,
            soft_deleted = if (orderApiModel.softDeleted) 1L else 0,
            total_quantity = orderApiModel.totalQuantity,
            billing_address = if (orderApiModel.billingAddress != null) Json.encodeToString(
                orderApiModel.billingAddress
            ) else null,
            shipping_address = if (orderApiModel.billingAddress != null) Json.encodeToString(
                orderApiModel.shippingAddress
            ) else null,
            tax_info = Json.encodeToString(orderApiModel.taxInfoApiModels),
            created_at = orderApiModel.createdAt,
            updated_at = orderApiModel.updatedAt,
            synced = 1,
            created_by = orderApiModel.created_by,
            updated_by = orderApiModel.updated_by,
            discount = orderApiModel.discount?.let { Json.encodeToString(it) },
            price_mode = orderApiModel.priceMode,
            overall_discount_mode = orderApiModel.overallDiscountMode,
        )
    }
}


fun List<OrderApiModel>.asItemDatabaseModel(): List<OrderItemEntity> {
    val orderItems = mutableListOf<OrderItemEntity>()
    this.forEach { orderApiModel ->
        orderItems.addAll(orderApiModel.orderItems.map { item ->
            OrderItemEntity(
                seq_id = 0,
                id = item.id,
                total_cost = item.totalCost,
                base_price = item.basePrice,
                total_tax = item.totalTax,
                active = if (item.active) 1 else 0,
                soft_deleted = if (item.softDeleted) 1 else 0,
                tax_info = Json.encodeToString(item.taxInfoApiModels),
                description = item.description,
                mrp = item.mrp,
                dp = item.dp,
                selling_price = item.price,
                product_price = item.productPrice,
                item_no = 0,
                order_id = item.orderId,
                product_id = item.productId,
                quantity = item.quantity,
                tax_code = item.taxCode,
                discount = item.discount?.let { Json.encodeToString(it) },
                // unit/variant + pricing snapshot must survive the pull — omitting them made every
                // sync overwrite the local row with a blank unit (and dropped the 009 snapshot).
                unit_id = item.unitId,
                base_quantity = item.baseQuantity,
                variant_sku = item.variantSku,
                resolved_unit_price_minor = item.resolvedUnitPriceMinor,
                currency = item.currency,
                price_source = item.priceSource,
                matched_price_list_uid = item.matchedPriceListUid,
                applied_tier_min_qty = item.appliedTierMinQty,
                below_moq = if (item.belowMoq == true) 1 else 0,
            )
        })
    }
    return orderItems
}