package com.ampairs.order.db.dao

import androidx.paging.PagingSource
import androidx.room3.Dao
import androidx.room3.Insert
import androidx.room3.OnConflictStrategy
import androidx.room3.Query
import androidx.room3.Transaction
import androidx.room3.Update
import com.ampairs.order.db.entity.OrderEntity
import com.ampairs.order.db.entity.OrderItemEntity
import com.ampairs.order.db.model.OrderModel

@Dao
interface OrderDao {

    @Query("SELECT * FROM orderEntity WHERE id = :id")
    suspend fun selectById(id: String): OrderEntity?

    @Transaction
    @Query("SELECT * FROM orderEntity WHERE id = :id")
    suspend fun getOrderById(id: String): OrderModel?

    @Query("SELECT * FROM orderEntity WHERE active = 1 ORDER BY order_date DESC")
    suspend fun selectAll(): List<OrderEntity>

    @Query("SELECT * FROM orderEntity WHERE customer_id = :customerId AND active = 1 ORDER BY order_date DESC")
    suspend fun getOrdersByCustomer(customerId: String): List<OrderEntity>

    @Query("SELECT * FROM orderEntity WHERE customer_id = :customerId AND active = 1 ORDER BY order_date DESC")
    suspend fun getOrdersByToCustomer(customerId: String): List<OrderEntity>

    @Query("SELECT * FROM orderEntity WHERE status = :status AND active = 1 ORDER BY order_date DESC")
    suspend fun getOrdersByStatus(status: String): List<OrderEntity>

    @Query("SELECT * FROM orderEntity WHERE order_number LIKE '%' || :searchText || '%' AND active = 1 ORDER BY order_date DESC")
    suspend fun getOrdersByNumber(searchText: String): List<OrderEntity>

    @Query("SELECT * FROM orderEntity WHERE customer_name LIKE '%' || :searchText || '%' AND active = 1 ORDER BY order_date DESC")
    suspend fun getOrdersByCustomerName(searchText: String): List<OrderEntity>

    @Query("SELECT * FROM orderEntity WHERE order_date BETWEEN :startDate AND :endDate AND active = 1 ORDER BY order_date DESC")
    suspend fun getOrdersByDateRange(startDate: String, endDate: String): List<OrderEntity>

    // Highest local ORD-#### sequence — order numbers are client-assigned at save (design v2).
    @Query("SELECT max(CAST(substr(order_number, 5) AS INTEGER)) FROM orderEntity WHERE order_number LIKE 'ORD-%'")
    suspend fun maxOrderSequence(): Long?

    @Query("SELECT count(*) FROM orderEntity WHERE active = 1")
    suspend fun countOrders(): Int

    @Query("SELECT count(*) FROM orderEntity WHERE customer_id = :customerId AND active = 1")
    suspend fun countOrdersByCustomer(customerId: String): Int

    @Query("SELECT count(*) FROM orderEntity WHERE status = :status AND active = 1")
    suspend fun countOrdersByStatus(status: String): Int

    @Query("SELECT * FROM orderEntity WHERE active = 1 ORDER BY order_date DESC LIMIT :limit OFFSET :offset")
    suspend fun getOrdersPaginated(limit: Long, offset: Long): List<OrderEntity>

    @Query("SELECT * FROM orderEntity WHERE synced = 0 AND active = 1")
    suspend fun getUnsyncedOrders(): List<OrderEntity>

    @Query("SELECT SUM(total_cost) FROM orderEntity WHERE active = 1")
    suspend fun getTotalOrderValue(): Double?

    @Query("SELECT SUM(total_cost) FROM orderEntity WHERE customer_id = :customerId AND active = 1")
    suspend fun getTotalOrderValueByCustomer(customerId: String): Double?

    @Query("SELECT SUM(total_cost) FROM orderEntity WHERE order_date BETWEEN :startDate AND :endDate AND active = 1")
    suspend fun getTotalOrderValueByDateRange(startDate: String, endDate: String): Double?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insert(order: OrderEntity)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertAll(orders: List<OrderEntity>)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertOrderItems(orders: List<OrderItemEntity>)

    @Update
    suspend fun update(order: OrderEntity)

    @Query("UPDATE orderEntity SET synced = 1 WHERE id = :id")
    suspend fun markAsSynced(id: String)

    @Query("UPDATE orderEntity SET status = :status WHERE id = :id")
    suspend fun updateStatus(id: String, status: String)

    @Query("UPDATE orderEntity SET soft_deleted = 1 WHERE id = :id")
    suspend fun softDelete(id: String)

    @Query("DELETE FROM orderEntity WHERE id = :id")
    suspend fun deleteById(id: String)

    // Hard-delete line items the server reports removed (active = 0) on pull, and clean up locally
    // soft-deleted lines once the order push has confirmed the deletion on the server.
    @Query("DELETE FROM orderItemEntity WHERE id IN (:ids)")
    suspend fun deleteOrderItemsByIds(ids: List<String>)

    @Query("DELETE FROM orderItemEntity WHERE order_id = :orderId AND active = 0")
    suspend fun deleteInactiveOrderItems(orderId: String)

    @Query("DELETE FROM orderEntity")
    suspend fun deleteAll()

    // For Paging3 support
    @Query("SELECT * FROM orderEntity WHERE active = 1 ORDER BY order_date DESC")
    fun getAllOrdersPagingSource(): PagingSource<Int, OrderEntity>

    @Query("SELECT * FROM orderEntity WHERE customer_id = :customerId AND active = 1 ORDER BY order_date DESC")
    fun getOrdersByCustomerPagingSource(customerId: String): PagingSource<Int, OrderEntity>

    @Query("SELECT * FROM orderEntity WHERE order_number LIKE '%' || :searchText || '%' AND active = 1 ORDER BY order_date DESC")
    fun getOrdersBySearchPagingSource(searchText: String): PagingSource<Int, OrderEntity>

    // Order list v2 (docs/design/order-list-and-view): one search box matches the number and the
    // buyer/seller names; status / invoiced / offline predicates compose on top.
    @Query(
        """
        SELECT * FROM orderEntity
        WHERE active = 1
          AND (:searchText = '' OR order_number LIKE '%' || :searchText || '%'
               OR customer_name LIKE '%' || :searchText || '%')
          AND (:status = '' OR status = :status)
          AND (:invoicedOnly = 0 OR (invoice_ref_id IS NOT NULL AND invoice_ref_id != ''))
          AND (:unsyncedOnly = 0 OR synced = 0)
        ORDER BY order_date DESC
        """
    )
    fun getOrdersFilteredPagingSource(
        searchText: String,
        status: String,
        invoicedOnly: Int,
        unsyncedOnly: Int,
    ): PagingSource<Int, OrderEntity>

    @Transaction
    suspend fun updateOrders(orders: List<OrderEntity>, orderItems: List<OrderItemEntity>) {
        insertAll(orders)
        insertOrderItems(orderItems)
    }

    /**
     * Save a locally edited order with its lines in one step, so a push never sees half of it.
     * Lines missing from [items] are soft-deleted, so the deletion rides along on the next push.
     */
    @Transaction
    suspend fun saveOrder(order: OrderEntity, items: List<OrderItemEntity>) {
        val currentIds = items.mapTo(mutableSetOf()) { it.id }
        val removed = getOrderById(order.id)?.orderItems.orEmpty()
            .filter { it.id !in currentIds && it.active == 1 }
            .map { it.copy(active = 0, soft_deleted = 1) }
        insert(order)
        insertOrderItems(items + removed)
    }

    /**
     * Settle an order after the server accepted [pushed]: mark it synced and drop its soft-deleted
     * lines. Does nothing if the order or a line was edited while the push was in flight — the edit
     * stays unsynced.
     */
    @Transaction
    suspend fun markPushed(pushed: OrderModel) {
        val current = getOrderById(pushed.order.id) ?: return
        if (current.order != pushed.order || current.orderItems.toSet() != pushed.orderItems.toSet()) return
        markAsSynced(pushed.order.id)
        deleteInactiveOrderItems(pushed.order.id)
    }
}
