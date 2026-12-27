package com.ampairs.product.domain

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.ampairs.product.api.model.InventoryApiModel
import com.ampairs.product.api.model.ProductApiModel
import com.ampairs.product.db.entity.ProductEntity
import kotlinx.serialization.json.Json
import kotlin.time.Clock
import kotlin.time.ExperimentalTime

data class Product(
    var id: String = "",
    var name: String = "",
    var code: String = "",
    var groupId: String = "",
    var brandId: String = "",
    var categoryId: String = "",
    var subCategoryId: String = "",
    var active: Boolean = true,
    var softDeleted: Boolean = false,
    var taxCode: String = "",
    var index: Int = 0,
    var mrp: Double = 0.0,
    var dp: Double = 0.0,
    var sellingPrice: Double = 0.0,
    var baseUnitId: String? = null,
    var baseUnit: Unit? = null,
    var taxInfos: List<TaxInfo>? = null,
    var description: String = "",
    var stockQuantity: Double? = null,
    var lowStockAlert: Double? = null,
    var categoryName: String? = null,
    var brandName: String? = null,
    var productType: ProductType? = null,
    var serviceType: ServiceType? = null,
    var hasVariants: Boolean = false,
    var attributes: Map<String, String> = emptyMap(),
    var variants: List<ProductVariant>? = null,
    // var inventory: Inventory? = null
) {
    var quantity: Double by mutableStateOf(0.0)

    val isLowStock: Boolean
        get() = stockQuantity != null && lowStockAlert != null && stockQuantity!! <= lowStockAlert!!

    /**
     * Get total stock across all variants (if product has variants)
     * Otherwise returns the product's own stock quantity
     */
    val totalStock: Double
        get() {
            val variantList = variants
            return if (hasVariants && variantList != null) {
                variantList.sumOf { it.stockQuantity }
            } else {
                stockQuantity ?: 0.0
            }
        }

    /**
     * Check if any variant is low on stock
     */
    val hasLowStockVariants: Boolean
        get() {
            val variantList = variants
            return hasVariants && variantList?.any { it.isLowStock } == true
        }
}

fun ProductEntity.asDomainModel(): Product {
    return Product(
        id = this.id,
        name = this.name,
        code = this.code,
        groupId = this.group_id ?: "",
        categoryId = this.category_id ?: "",
        brandId = this.brand_id ?: "",
        subCategoryId = this.sub_category_id ?: "",
        active = this.active == 1,
        taxCode = this.tax_code,
        mrp = this.mrp,
        dp = this.dp,
        baseUnit = null,
        // Carry the base unit id through — the fast-entry composer resolves a line's sellable units
        // from ProductSummary.baseUnitId, so omitting it here left every picked product with a blank
        // unit (the nameless "(base)" fallback). toDomainProduct() already maps this; keep them in sync.
        baseUnitId = this.base_unit,
        sellingPrice = this.selling_price,
        description = this.description ?: "",
        stockQuantity = this.stock_quantity,
        lowStockAlert = this.low_stock_alert,
        productType = this.product_type?.let { type ->
            try { ProductType.valueOf(type) } catch (e: Exception) { null }
        },
        serviceType = this.service_type?.let { type ->
            try { ServiceType.valueOf(type) } catch (e: Exception) { null }
        },
        hasVariants = this.has_variants == 1,
        attributes = this.attributes_json?.let {
            try { Json.decodeFromString<Map<String, String>>(it) } catch (e: Exception) { null }
        } ?: emptyMap()
    )
}

@OptIn(ExperimentalTime::class)
fun Product.asDatabaseModel(): ProductEntity {
    return ProductEntity(
        seq_id = 0,
        id = this.id,
        name = this.name,
        code = this.code,
        group_id = this.groupId,
        category_id = this.categoryId,
        brand_id = this.brandId,
        sub_category_id = this.subCategoryId,
        active = if (this.active) 1 else 0,
        tax_code = this.taxCode,
        mrp = this.mrp,
        dp = this.dp,
        selling_price = this.sellingPrice,
        base_unit = this.baseUnitId ?: "",
        created_at = "",
        updated_at = "",
        last_updated = Clock.System.now().toEpochMilliseconds(),
        soft_deleted = if (this.softDeleted) 1 else 0,
        synced = 0,
        description = this.description,
        stock_quantity = this.stockQuantity,
        low_stock_alert = this.lowStockAlert,
        product_type = this.productType?.name,
        service_type = this.serviceType?.name,
        has_variants = if (this.hasVariants) 1 else 0,
        attributes_json = this.attributes.takeIf { it.isNotEmpty() }?.let { Json.encodeToString(it) }
    )
}

fun List<ProductEntity>.asProductApiModel(): List<ProductApiModel> {
    return map {
        it.asProductApiModel()
    }
}

fun ProductEntity.asProductApiModel(): ProductApiModel {
    return ProductApiModel(
        id = this.id,
        refId = this.ref_id,
        name = this.name,
        code = this.code,
        description = this.description,
        groupId = this.group_id ?: "",
        categoryId = this.category_id ?: "",
        brandId = this.brand_id ?: "",
        subCategoryId = this.sub_category_id ?: "",
        active = this.active == 1,
        // The backend keys deletions on status; a soft-deleted row must push as DELETED so the
        // server soft-deletes it (and unlists it from the storefront). Otherwise it stays ACTIVE.
        status = if (this.soft_deleted == 1) "DELETED" else "ACTIVE",
        taxCode = this.tax_code,
        mrp = this.mrp,
        dp = this.dp,
        baseUnit = null,
        baseUnitId = this.base_unit,
        // Mirror the unit into unit_id too so a mobile-side edit keeps the backend's unit_id
        // consistent (the app treats base_unit as the single canonical unit).
        unitId = this.base_unit,
        inventory = InventoryApiModel(
            productId = this.id,
            baseUnitId = this.base_unit,
            stock = this.stock_quantity ?: 0.0,
            mrp = this.mrp,
            dp = this.dp,
            sellingPrice = this.selling_price,
            taxCode = this.tax_code,
            active = this.active == 1,
        ),
        sellingPrice = this.selling_price,
        createdAt = this.created_at ?: "",
        updatedAt = this.updated_at ?: "",
        images = arrayListOf(),
        lastUpdated = 0,
        softDeleted = this.soft_deleted == 1,
        taxCodes = arrayListOf(),
        unitConversions = arrayListOf(),
        attributes = this.attributes_json?.let {
            try { Json.decodeFromString<Map<String, String>>(it) } catch (e: Exception) { null }
        },
    )
}

fun List<ProductEntity>.asProductDomainModel(): List<Product> {
    return map {
        it.asDomainModel()
    }
}

fun List<ProductApiModel>.asDatabaseModel(): List<ProductEntity> {
    return map {
        ProductEntity(
            seq_id = 0,
            id = it.id,
            ref_id = it.refId,
            name = it.name,
            code = it.code,
            description = it.description,
            group_id = it.groupId,
            brand_id = it.brandId,
            category_id = it.categoryId,
            sub_category_id = it.subCategoryId,
            active = if (it.active) 1 else 0,
            tax_code = it.taxCode,
            last_updated = it.lastUpdated,
            created_at = it.createdAt,
            updated_at = it.updatedAt,
            mrp = it.mrp,
            dp = it.dp,
            // Fall back to the product's primary unit_id (and inventory base unit) when the
            // dedicated base_unit_id is absent — many products carry their unit only in unit_id,
            // and without this the app resolves no base unit at all (blank unit dropdown).
            base_unit = it.baseUnitId?.takeIf { id -> id.isNotBlank() }
                ?: it.unitId?.takeIf { id -> id.isNotBlank() }
                ?: it.inventory?.baseUnitId,
            stock_quantity = it.inventory?.stock,
            selling_price = it.sellingPrice,
            soft_deleted = if (it.softDeleted) 1 else 0,
            synced = 1,
            attributes_json = it.attributes?.takeIf { m -> m.isNotEmpty() }?.let { m -> Json.encodeToString(m) }
        )
    }
}

// fun List<ProductApiModel>.asInventoryDatabaseModel(): List<InventoryEntity> {
//     return map {
//         InventoryEntity(
//             seq_id = 0,
//             id = it.inventory?.id ?: "",
//             product_id = it.inventory?.productId ?: "",
//             description = it.inventory?.description ?: "",
//             last_updated = it.inventory?.lastUpdated,
//             created_at = it.inventory?.createdAt,
//             updated_at = it.inventory?.updatedAt,
//             mrp = it.inventory?.mrp ?: 0.0,
//             dp = it.inventory?.dp ?: 0.0,
//             unit_id = it.inventory?.baseUnitId,
//             selling_price = it.inventory?.sellingPrice ?: 0.0,
//             buying_price = it.inventory?.buyingPrice ?: 0.0,
//             stock = it.inventory?.stock ?: 0.0,
//             active = if (it.inventory?.active == true) 1 else 0,
//             soft_deleted = if (it.inventory?.softDeleted == true) 1 else 0,
//             custom_fields = null,
//             synced = 1,
//         )
//     }
// }

