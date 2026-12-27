package com.ampairs.business.data.repository

import com.ampairs.business.data.api.BusinessApi
import com.ampairs.business.data.db.BusinessDao
import com.ampairs.business.data.db.toDomain
import com.ampairs.business.data.db.toEntity
import com.ampairs.business.domain.*
import com.ampairs.sync.SyncEntity
import com.ampairs.sync.db.SyncStateDao
import dev.zacsweers.metro.Inject
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import kotlin.time.Clock


@Inject
class BusinessRepository(
    private val businessDao: BusinessDao,
    private val businessApi: BusinessApi,
    private val syncStateDao: SyncStateDao,
) {

    fun observeBusiness(): Flow<Business?> = businessDao.observeBusiness().map { it?.toDomain() }

    suspend fun getCachedBusiness(): Business? = businessDao.getBusiness()?.toDomain()

    /** Saves an edit locally; CentralSyncService sends it through BusinessSyncDelegate. */
    private suspend fun saveLocally(business: Business): Business {
        require(business.id.isNotBlank()) { "Business uid must be set" }
        val entity = business.toEntity(markSynced = false)
        businessDao.upsertBusiness(
            entity.copy(localCreatedAt = businessDao.getBusiness()?.localCreatedAt ?: entity.localCreatedAt)
        )
        markPending()
        return business
    }

    private suspend fun markPending() =
        syncStateDao.markPendingPush(SyncEntity.BUSINESS, Clock.System.now().toEpochMilliseconds())

    suspend fun checkBusinessExists(): Result<Boolean> {
        return businessApi.checkBusinessExists()
    }

    suspend fun createBusinessProfile(request: BusinessCreateRequest): Result<BusinessProfile> {
        val payload = BusinessPayload(
            name = request.name,
            businessType = BusinessType.valueOf(request.businessType),
            description = request.description,
            ownerName = request.ownerName,
            addressLine1 = request.addressLine1,
            addressLine2 = request.addressLine2,
            city = request.city,
            state = request.state,
            postalCode = request.postalCode,
            country = request.country,
            latitude = request.latitude,
            longitude = request.longitude,
            phone = request.phone,
            email = request.email,
            website = request.website,
            timezone = request.timezone,
            currency = request.currency,
            language = request.language,
            dateFormat = request.dateFormat,
            timeFormat = request.timeFormat,
            openingHours = request.openingHours,
            closingHours = request.closingHours,
            operatingDays = request.operatingDays,
            active = true,
            customAttributes = null
        )

        return businessApi.createBusiness(payload).map { it.toProfile() }
    }

    /** Pulls the profile. A local edit that was not sent yet is kept. */
    suspend fun fetchFromRemote(): Result<Business> {
        val result = businessApi.getBusiness()
        result.onSuccess { remote ->
            val replaced = businessDao.saveFromServer(remote.toEntity(markSynced = true))
            // Older app versions left unsent edits without flagging them.
            if (!replaced && syncStateDao.pendingPushRequest(SyncEntity.BUSINESS) == null) markPending()
        }
        return result
    }

    // ==================== Specific Section Methods ====================

    suspend fun fetchBusinessOverview(): Result<BusinessOverview> {
        val cached = getCachedBusiness()
        if (cached != null) return Result.success(cached.toOverview())
        return businessApi.getBusinessOverview()
    }

    suspend fun fetchBusinessProfile(): Result<BusinessProfile> {
        val cached = getCachedBusiness()
        if (cached != null) return Result.success(cached.toProfile())
        return fetchFromRemote().map { business -> business.toProfile() }
    }

    suspend fun updateBusinessProfile(request: BusinessProfileUpdateRequest): Result<BusinessProfile> {
        val base = getCachedBusiness()
            ?: fetchFromRemote().getOrNull()
            ?: return Result.failure(Exception("No business data available offline"))

        val updated = base.copy(
            name = request.name,
            businessType = BusinessType.valueOf(request.businessType),
            description = request.description,
            ownerName = request.ownerName,
            addressLine1 = request.addressLine1,
            addressLine2 = request.addressLine2,
            city = request.city,
            state = request.state,
            postalCode = request.postalCode,
            country = request.country,
            latitude = request.latitude,
            longitude = request.longitude,
            phone = request.phone,
            email = request.email,
            website = request.website,
            active = request.active,
            // The profile form does not carry them.
            customAttributes = request.customAttributes ?: base.customAttributes
        )

        return Result.success(saveLocally(updated).toProfile())
    }

    suspend fun fetchBusinessOperations(): Result<BusinessOperations> {
        val cached = getCachedBusiness()
        if (cached != null) return Result.success(cached.toOperations())
        return fetchFromRemote().map { business -> business.toOperations() }
    }

    suspend fun updateBusinessOperations(request: BusinessOperationsUpdateRequest): Result<BusinessOperations> {
        val base = getCachedBusiness()
            ?: fetchFromRemote().getOrNull()
            ?: return Result.failure(Exception("No business data available offline"))

        val updated = base.copy(
            timezone = request.timezone,
            currency = request.currency,
            language = request.language,
            dateFormat = request.dateFormat,
            timeFormat = request.timeFormat,
            openingHours = request.openingHours,
            closingHours = request.closingHours,
            operatingDays = request.operatingDays
        )

        return Result.success(saveLocally(updated).toOperations())
    }

    suspend fun syncFromRemote(): Result<Business> = fetchFromRemote()
}

private fun Business.toOperations() = BusinessOperations(
    uid = id,
    timezone = timezone,
    currency = currency,
    language = language,
    dateFormat = dateFormat,
    timeFormat = timeFormat,
    openingHours = openingHours,
    closingHours = closingHours,
    operatingDays = operatingDays
)

private fun Business.toOverview() = BusinessOverview(
    uid = id,
    seqId = seqId ?: "",
    name = name,
    businessType = businessType.name,
    currency = currency,
    timezone = timezone,
    email = email,
    phone = phone,
    address = listOfNotNull(addressLine1, city, state).joinToString(", "),
    active = active,
    createdAt = createdAt,
    updatedAt = updatedAt
)

private fun Business.toProfile() = BusinessProfile(
    uid = id,
    seqId = seqId ?: "",
    name = name,
    businessType = businessType.name,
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
    active = active,
    customAttributes = customAttributes,
    createdAt = createdAt,
    updatedAt = updatedAt
)
