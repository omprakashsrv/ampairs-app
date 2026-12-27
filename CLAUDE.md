# CLAUDE.md

This file provides guidance to Claude Code (claude.ai/code) when working with code in this repository.

@.claude/rules.md
@.claude/memory/project_architecture.md
@.claude/memory/project_versions.md
@.claude/memory/feedback_critical_patterns.md
@.claude/memory/feedback_kmp_rules.md
@.claude/memory/feedback_agent_models.md
@.claude/skills/cmp-practices/SKILL.md
@.claude/skills/offline-sync/SKILL.md
@.claude/skills/metro-di/SKILL.md

## Project Overview

**Ampairs Mobile Application** is a Kotlin Multiplatform business management client that integrates with the Ampairs Spring Boot backend system. It targets **Android, iOS, Desktop (JVM), and WebAssembly** platforms using **Compose Multiplatform** with an **offline-first architecture**.

### System Integration

This mobile app is part of a **three-tier Ampairs ecosystem**:

1. **Backend (Spring Boot + Kotlin)** - `/ampairs_service` + domain modules
2. **Web Frontend (Angular + Material Design 3)** - `/ampairs-web`
3. **Mobile App (Kotlin Multiplatform)** - `/ampairs-app` ← **THIS PROJECT**

**Backend Integration**: Consumes REST APIs from Spring Boot backend with JWT authentication, multi-tenant support, and offline-first synchronization.

---

## Module Structure

The project uses a **multi-module Gradle architecture** with clear separation of concerns:

```
ampairs-app/
├── shared/                    # Compose Multiplatform UI, navigation, DI root
│   └── src/{commonMain, androidMain, iosMain, desktopMain, wasmJsMain}/
├── androidApp/                # Android entry point (main business app)
├── desktopApp/                # Desktop (JVM) application entry point
├── iosApp/                    # iOS Xcode project wrapper
├── clientApp/                 # White-label storefront app pinned to ONE store (-Pclient=<id>)
├── marketplaceApp/            # Multi-store storefront app (directory → pick store → isolated DB)
├── shared-ecom/               # Shared storefront UI/logic for clientApp + marketplaceApp
├── clients/                   # Per-client white-label config (e.g. clients/ambika/)
├── data/
│   ├── common/                # DB factories, paths, DataStore, ApiUrlBuilder, Response<T>
│   ├── database/              # AmpairsAppDatabase + AmpairsWorkspaceDatabase: all entities/DAOs/migrations
│   ├── sync/                  # CentralSyncService, SyncDelegate (SyncEntity + sync state live in data/database)
│   └── event/                 # WebSocket/STOMP real-time events (Krossbow)
├── tally/                     # Tally ERP integration (JVM-only, XML)
├── whispercpp/                # whisper.cpp bindings for on-device STT (agent voice)
├── printing/{core,render,transport}   # Printing engine (templates, rendering, transports)
└── feature/                   # 25 impl + 10 -api contract modules
    ├── auth/ (+auth-api)      # Phone/OTP authentication, JWT, device management
    ├── agent/                 # AI assistant: chat, agentic actions, text-to-SQL, voice
    ├── business/              # Business profile and configuration
    ├── customer/ (+customer-api)  # CRM: customers, groups, types, images
    ├── ecom/ (+ecom-api)      # Storefront/ecom feature (catalog, cart, checkout)
    ├── file/ (+file-api)      # File/image upload and sync
    ├── form/ (+form-api)      # Dynamic entity form configuration
    ├── formwidgets/           # Reusable form widget components
    ├── inventory/ (+inventory-api)  # Stock tracking and movement
    ├── invoice/               # Invoice creation, GST, PDF
    ├── notification/          # Notifications
    ├── order/                 # Order management and pricing
    ├── payment/               # Payments
    ├── pricing/               # Pricing and offers
    ├── printing/              # Printing UI/feature layer (on printing/{core,render,transport})
    ├── product/ (+product-api)    # Product catalog, variants, categories
    ├── purchase/              # Purchases
    ├── sequence/              # Document number sequences
    ├── store/                 # Workspace settings (offline-sync; module toggles like tax-inclusive pricing, discount visibility)
    ├── subscription/ (+subscription-api)  # In-app billing (StoreKit/Play Billing)
    ├── supplier/              # Supplier management
    ├── tax/ (+tax-api)        # Tax codes, configurations, calculator
    ├── unit/ (+unit-api)      # Unit and unit conversion management
    ├── update/                # In-app update management
    └── workspace/             # Multi-tenant workspace, navigation, members
```

**`:api` / `:impl` split** — cross-feature dependencies go through the thin `-api` module only
(interfaces + shared domain models). An impl module never appears in another feature's
`build.gradle.kts`. See `docs/api-impl-split-pattern.md`. Some modules (data-common, auth-api, auth,
sync, event) are published to GitHub Packages — see `docs/published-modules.md`.

**Each feature module follows this internal structure:**
```
feature/{name}/src/
├── commonMain/kotlin/com/ampairs/{name}/
│   ├── data/api/              # API interface + implementation
│   ├── data/db/               # Entity↔domain mappers only (entities/DAOs live in :data:database)
│   ├── data/repository/       # Repository implementations
│   ├── domain/                # Business logic, domain models
│   ├── di/                    # Metro DI module definitions
│   └── ui/                   # Compose screens and ViewModels
├── androidMain/               # Android-specific DI, DB factories
├── iosMain/                   # iOS-specific DI, DB factories
└── desktopMain/               # Desktop-specific DI, DB factories
```

---

## Technology Stack

| Concern | Library | Version |
|---|---|---|
| Language | Kotlin KMP | 2.4.0 |
| Build | AGP / KSP | 9.3.0 / 2.3.10 |
| UI | Compose Multiplatform | 1.11.1 (Material 1.9.0) |
| DI | Metro | 1.2.1 |
| Database | Room KMP (androidx.room3) | 3.0.0 |
| HTTP | Ktor | 3.5.1 |
| Navigation | Navigation3 (AndroidX) | 1.1.1 |
| Image loading | Coil | 3.5.0 |
| Serialization | kotlinx.serialization | (kotlin-bundled) |
| Date/Time | kotlinx.datetime | 0.8.0 |
| Coroutines | kotlinx.coroutines | 1.11.0 |
| Logging | Kermit | 2.1.0 |
| Crash reporting | Sentry KMP | 0.27.0 |
| Firebase | Crashlytics / Analytics / Perf / FCM | BOM 34.15.0 |
| Real-time | Krossbow (STOMP/WebSocket) | 9.3.0 |
| Preferences | DataStore | 1.2.1 |
| Background sync | WorkManager (Android) | 2.11.2 |
| Paging | AndroidX Paging | 3.5.0 |
| In-app billing | Play Billing / StoreKit | 9.1.0 |
| File picking | FileKit | 0.14.2 |
| Maps | Maps Compose (Android) | 8.3.0 |
| Permissions | Accompanist (Android) / Grant | 0.37.3 / 2.2.1 |
| Adaptive UI | Material3 Adaptive | 1.2.0 |
| Location | Play Services Location (Android) | 21.3.0 |
| UUID | benasher44/uuid | 0.8.4 |
| On-device LLM (agent) | LiteRT-LM | 0.13.1 |
| Speech-to-text | whisper-jni (desktop) / whisper.cpp (iOS) / Vosk | 1.7.1 / 1.9.1 / 0.3.38 |
| Desktop print preview | OpenJFX WebView | 21.0.5 |

**Removed** (do not reference in new code): Material Kolor, Wire/protobuf, Moko Permissions, AWS SDK Kotlin.

**Android SDK**: Min 24 / Target 36 / Compile 37 | **Java**: 21+ | **App version**: 1.0.23 (versionCode 100023)

---

## Architecture

### Offline-First with CentralSyncService

- **Pattern**: Repository → Room DB (source of truth) + `CentralSyncService` for background sync
- **Layers**: Presentation (Compose/MVI) → ViewModel → Repository → Room DB; network only via `SyncDelegate`
- **Sync**: Database-first writes (`synced = false`), `SyncStateDao.markPendingPush()` triggers automatic bulk push via `CentralSyncService` → `{Name}SyncDelegate`

### Navigation with Navigation3

Navigation3 replaces the old Androidx Navigation Compose. Routes implement `NavKey`:

```kotlin
// Routes.kt - Top-level module routes
@Serializable
sealed interface Route : NavKey {
    @Serializable data object Login : Route
    @Serializable data object Workspace : Route
    @Serializable data object Customer : Route
    @Serializable data object Product : Route
    @Serializable data object Order : Route
    @Serializable data object Invoice : Route
    @Serializable data object Tax : Route
    @Serializable data object Agent : Route
    @Serializable data class FormConfig(val entityType: String = "") : Route
    // ... etc.
}

// Sub-routes per feature
@Serializable sealed interface CustomerRoute : NavKey { ... }
@Serializable sealed interface AuthRoute : NavKey { ... }
```

Navigation is implemented via **entry providers** in `shared/src/commonMain/kotlin/com/ampairs/navigation/providers/`:
- `AuthEntryProvider`, `CustomerEntryProvider`, `ProductEntryProvider`, etc.
- Combined via `CombinedEntryProvider` → `AppNavigationNav3.kt`

### State Management (MVI)

- **ViewModels**: 52+ ViewModels using `metroViewModel()` / `assistedMetroViewModel()`
- **State**: `StateFlow<UiState>` + `SharedFlow<UiEvent>` in each ViewModel
- **Resource**: `Resource<T>` wrapper for Loading/Success/Error states

### Dependency Injection with Metro

Each feature uses Metro DI with `@ContributesTo` platform modules and `@Inject` on repositories/DAOs:

```
{Feature}AndroidModule.kt (androidMain)   ← @ContributesTo(WorkspaceScope), @Provides DB
{Feature}IosModule.kt (iosMain)
{Feature}DesktopModule.kt (desktopMain)
@Inject classes in commonMain             ← DAOs, Repos, ViewModels
```

**CRITICAL**: All workspace-aware databases use `@SingleIn(WorkspaceScope::class)`. See `/metro-di` and the Workspace-Scoped Database section.

---

## Build Commands

### Android
```bash
./gradlew androidApp:assembleDebug
./gradlew androidApp:installDebug
./gradlew androidApp:assembleRelease
```

### Desktop
```bash
./gradlew desktopApp:run
./gradlew desktopApp:package
```

### iOS
```bash
./gradlew shared:embedAndSignAppleFrameworkForXcode
# Or compile for simulator testing:
./gradlew shared:compileKotlinIosSimulatorArm64
```

### Compilation Tests (KMP Validation)
```bash
# Validate all targets compile
./gradlew shared:compileKotlinIosSimulatorArm64
./gradlew androidApp:compileDebugKotlin
./gradlew desktopApp:compileKotlin
```

### Enforced by tests
`ArchitectureRulesTest` checks `.claude/rules.md` in every module and `SyncFieldsTest` compares the sync
models with the backend. If one fails, fix the code, not its list: `docs/architecture-rules.md`,
`docs/sync-contract-test.md`. PR CI also wants tests for 60% of the changed lines.
```bash
./gradlew :shared:desktopTest
```

### Cleanup
```bash
./gradlew clean
./cleanup.sh
```

---

## Key Development Patterns

### Import Paths — Check These First

```kotlin
// Correct package paths
com.ampairs.common.id_generator.UidGenerator     // NOT .util.UidGenerator
com.ampairs.common.model.Response                 // NOT .core.domain.dto.ApiResponse
```

### API Layer Pattern

```kotlin
// URL building
ApiUrlBuilder.customerUrl("v1/groups")

// Response handling — data is nullable, no .success property
if (response.data != null && response.error == null) { ... }

// Logger signature
CustomerLogger.w("TagName", "message", exception)   // NOT warn()
```

### UID Generation

```kotlin
// ALWAYS generate UIDs in ViewModel before calling repository
val uid = UidGenerator.generateUid(Constants.UID_PREFIX)
// Format: {PREFIX}{YYYYMMDDHHMMSS}{RANDOM} — 32 chars total
```

### Form State Management

- Store backend IDs as `String`, not object references
- Separate display names from backend values
- Reference: `CustomerFormState` in `CustomerFormViewModel.kt`
- UI Dropdowns: load dynamic data from repositories, never hardcoded enums

### DTO Migration Order

`Backend Analysis → Domain Models → Entities → Repositories → ViewModels → UI`

Fix import issues before logic issues. Compile after each layer change.

---

## KMP Platform Compatibility — CRITICAL

Always use KMP-compatible APIs in `commonMain`. Platform-specific code goes in platform source sets via expect/actual.

### What NOT to use in commonMain

| Wrong (JVM-only) | Correct (KMP) |
|---|---|
| `System.currentTimeMillis()` | `Clock.System.now().toEpochMilliseconds()` |
| `Date()`, `Calendar`, `LocalDateTime` | `kotlinx.datetime.*` |
| `String.format()` | String interpolation `"$value"` |
| `Thread`, `synchronized {}` | `kotlinx.coroutines.*`, `@Volatile` |
| `java.io.File`, `java.nio.*` | expect/actual file operations |
| `UUID.randomUUID()` | KMP UUID library or expect/actual |
| `System.out.println()`, `Log.d()` | Kermit logger or expect/actual |
| `java.util.*` specifics | Kotlin stdlib collections |

### Quick Validation

```kotlin
// ❌ Wrong - platform import in commonMain
import java.util.Date
import android.util.Log

// ✅ Correct
import kotlinx.datetime.Clock
import kotlinx.coroutines.flow.Flow
```

### Platform-Specific Implementations

- `data/common/src/` contains `DatabasePathProvider.kt` (expect) + android/ios/desktop actuals
- `WorkspaceAwareDatabaseFactory.kt` (expect) + platform actuals — internal to the database
  providers in `:data:database` / storefront; feature modules never call it
- `BackNavigationHandler.kt` (expect) + platform actuals
- Firebase modules use expect/actual per platform (no Firebase on Desktop — stub)

---

## Workspace-Scoped Database Management

### Two consolidated databases — features never own one

All Room data lives in **two** databases defined in `:data:database`. A feature module never
declares its own `@Database`, never applies the Room/KSP Gradle plugins, and never provides a DB.

| Database | Scope | Holds | File |
|---|---|---|---|
| `AmpairsAppDatabase` | `@SingleIn(AppScope)` | auth (user/token/session), workspace registry + modules, agent model catalog — anything that exists before/across workspaces | `ampairs_app.db` |
| `AmpairsWorkspaceDatabase` | `@SingleIn(WorkspaceScope)` | every feature's workspace tables **plus** the sync state (`SyncStateEntity`) | Android `workspace_{slug}_main.db`; iOS/Desktop `workspace_{slug}/main.db` |

Both are provided by `DatabaseModule.{android,desktop,ios}.kt` in `:data:database`; the workspace DB
registers itself with `WorkspaceClosableRegistry`, so a workspace switch closes it and the new
`WorkspaceScope` child graph opens the next workspace's file — stale DB instances are impossible:

```
@SingleIn(WorkspaceScope) AmpairsWorkspaceDatabase → unscoped DAO @Provides → unscoped @Inject
Repositories → @ContributesIntoMap(WorkspaceScope::class) ViewModels
```

The storefront apps (`shared-ecom`) have their own `Storefront{App,Workspace,Directory}Database`
(also in `:data:database`) — same rules.

### Adding tables for a feature

1. **Entity + DAO** go in `data/database/src/commonMain/kotlin/com/ampairs/{feature}/data/db/{entity,dao}/`
   — keep the feature's own package, use `androidx.room3.*`. Entities must not import feature domain
   types (`:data:database` can't see them).
2. **Mappers** (`Entity ↔ domain`) stay in the feature module, same package (e.g. `XMappers.kt`).
3. **Register** in `AmpairsWorkspaceDatabase`: add to `entities = [...]` and an
   `abstract fun xDao(): XDao`; bump `version`.
4. **DAO provider**: `@Provides fun provideXDao(db: AmpairsWorkspaceDatabase): XDao = db.xDao()` in
   `data/database/.../di/WorkspaceDatabaseDaoModule.kt` (unscoped).
5. **Migration**: `migrations/WorkspaceMigrationNToM.kt`, added to `.addMigrations(...)` in all three
   `DatabaseModule.*.kt`. Copy each `CREATE TABLE`/`CREATE INDEX` verbatim from Room's exported
   `schemas/.../AmpairsWorkspaceDatabase/M.json` (`createSql`) so it passes Room's validation, and
   commit that `M.json`. `fallbackToDestructiveMigration` is **banned** on both databases.
6. **Feature `build.gradle.kts`**: `implementation(projects.data.database)` + `libs.room.runtime` —
   no `ksp`/`room` plugins, no `room {}` block, no platform DB modules.

The workspace version line is **shared and append-only** across every feature. Before bumping it,
check open branches/PRs that also bump it and take the next free number.

`WorkspaceDatabaseProvider` (`data/common`) is only a raw-`RoomDatabase` handle for code that needs a
connection rather than a DAO — today the agent's read-only `ModuleQueryExecutor`s. Use DAOs for
everything else.

See `/metro-di` for the WorkspaceScope child-graph lifecycle and `/offline-sync` for the sync layer.

### Verification Checklist for New Tables

- [ ] Entity + DAO in `:data:database` under the feature package; mappers in the feature
- [ ] Registered in `AmpairsWorkspaceDatabase` (`entities` + abstract DAO fun), `version` bumped
- [ ] Migration written from the exported schema JSON, registered on android/desktop/ios, `N.json` committed
- [ ] DAO `@Provides` added to `WorkspaceDatabaseDaoModule`
- [ ] Repositories: unscoped `@Inject`; ViewModels: `@ContributesIntoMap(WorkspaceScope::class)` + `@ViewModelKey` + `@Inject`

---

## Offline-First Data Architecture

### Core Principles

**1. Database-First Writes**
All CRUD saves to Room first (`synced = false`) and flags the entity `PENDING_PUSH` via
`SyncStateDao.markPendingPush(...)`. `CentralSyncService` then runs the bulk push through the
feature's `SyncDelegate` (the only layer that holds the API). The repository never calls the network.
If the push fails, data stays local and retries on reconnect.

**2. Client-Side UID Generation**
`UidGenerator.generateUid(prefix)` → `{PREFIX}{YYYYMMDDHHMMSS}{RANDOM}` (32 chars). Generate in ViewModel, never in repository.

**3. Incremental Sync with String Timestamps**
ISO 8601 strings (`yyyy-MM-ddTHH:mm:ss`) for natural string comparison. Server's `updatedAt` is authoritative for sync tracking.

**4. Paginated Batch Sync**
Default 100 records/batch, max 10,000/sync cycle. Loop protection with `hasNext` guard.

### Repository Create Pattern (local-only — the API lives in the SyncDelegate)

The repository never touches the network. It writes to Room and flags the entity for an automatic
bulk push via `SyncStateDao`; the `{Name}SyncDelegate` owns all API traffic. See `/offline-sync`.

```kotlin
@Inject
class EntityRepository(
    private val dao: EntityDao,
    private val syncStateDao: SyncStateDao,   // NOT the Api
) {
    suspend fun createEntity(entity: Entity): Result<Entity> {
        require(entity.uid.isNotBlank()) { "UID must be set by ViewModel" }
        dao.insertEntity(entity.toEntity().copy(synced = false))
        syncStateDao.markPendingPush(SyncEntity.ENTITY, Clock.System.now().toEpochMilliseconds())
        return Result.success(entity)
    }
    // delete: soft-delete (active = false, synced = false) + markPending — never just active = false
}
```

The push (bulk), pull (batched; permanently deletes server-`DELETED` rows) and backend-event refresh
live in `{Name}SyncDelegate`, which injects the `Api` + `Dao`. CentralSyncService observes the
`PENDING_PUSH` flag and drives the push automatically.

### Conflict Resolution

- Unsynced local changes always win over server data during pull sync
- Server UID conflicts: correct server response to maintain local UID
- Last-write-wins (server timestamp) for synced entities

---

## Dynamic Module Navigation

### Module Registry

`feature/workspace/src/commonMain/.../ModuleRegistry.kt` maps backend module codes to local routes:

```kotlin
"customer-management"  → Route.Customer
"product-management"   → Route.Product
"order-management"     → Route.Order
"invoice-management"   → Route.Invoice
"inventory-management" → not implemented → shows "Update App" dialog
```

### Navigation Flow

```
User taps module → tryNavigateToModule()
    → Registry lookup → found: navigate to Route.{Module}
    → Not found: show "Update App" dialog
    → Fallback: onModuleSelected callback
```

### Adding New Module Support

1. Create provider in `ModuleProviders.kt`
2. Register in `ModuleRegistry.initialize()`
3. Update `DynamicModuleNavigationService`

---

## DataStore — Key-Value Persistence

**IMPORTANT**: A fully configured `DataStore<Preferences>` already exists. Always reuse it for new persistence needs.

### Files
- `data/common/src/commonMain/.../createAppDataStore.kt` (expect + platform actuals)
- `data/common/src/commonMain/.../DataStoreAppPreferences.kt`
- `data/common/src/commonMain/.../DataStoreManager.kt`

### Storage Paths
- **Android**: `context.filesDir/app_preferences.preferences_pb`
- **Desktop**: `~/.ampairs/app_preferences.preferences_pb`
- **iOS**: `Documents/app_preferences.preferences_pb` (`@OptIn(ExperimentalForeignApi::class)`)

### Rules
- Add new preference keys to existing DataStore — never create a separate instance
- Pattern: `DataStore<Preferences>` singleton → Repository → Manager → UI (StateFlow)

---

## Theme System

- **Options**: `ThemePreference.SYSTEM / LIGHT / DARK` (default: LIGHT)
- **Manager**: `ThemeManager` with `StateFlow<ThemePreference>` and `@Composable isDarkTheme()`
- **Usage**: injected via Metro ViewModel or provided as `CompositionLocal` in `App.kt`
- **Apply**: `PlatformAmpairsTheme(darkTheme = themeManager.isDarkTheme())`
- **Set**: `themeManager.setThemePreference(ThemePreference.DARK)`
- **Colors**: Material 3 color schemes (Material Kolor was removed — don't reference it)

---

## Firebase Integration

Firebase is integrated per-platform with expect/actual:

- **Android/iOS**: Full Firebase (Crashlytics, Analytics, Performance, FCM)
- **Desktop**: Stub implementations (no Firebase SDK for JVM)

Files in `shared/src/`:
- `FirebaseModule.kt` (commonMain expect)
- `FirebaseModule.android.kt`, `FirebaseModule.ios.kt`, `FirebaseModule.desktop.kt`
- `FirebaseCrashlytics.kt`, `FirebaseAnalytics.kt`, `FirebasePerformance.kt`, `FirebaseMessaging.kt`

---

## iOS Platform Notes

- **Dispatchers**: Use `Dispatchers.Default` for IO in `iosMain` — `Dispatchers.IO` actual is internal on Kotlin/Native even at coroutines 1.10.2; `Dispatchers.IO` is safe only in `commonMain` (via expect)
- **File Paths**: Always use Documents directory (`getIosDatabasePath()`)
- **Metro Init**: App graph is created in `MainViewController` before launch
- **Foundation APIs**: Require `@OptIn(ExperimentalForeignApi::class)`
- **Navigation**: Side drawer pattern (no hardware back button)
- **Compilation test**: `./gradlew shared:compileKotlinIosSimulatorArm64`

---

## Form UI Standards

- **Focus Management**: `LocalFocusManager.current` with `KeyboardActions`
- **Field Navigation**: `ImeAction.Next` for non-last fields, `ImeAction.Done` for last
- **Single Line**: Use `singleLine = true` for proper IME action handling
- **TopAppBar**: No redundant `navigationIcon` when global nav drawer exists; no `onNavigateBack` param on form screens
- **Pattern**: Use `AppScreenWithHeader` consistently across all navigation files

---

## Common Issues & Solutions

| Issue | Solution |
|---|---|
| Stale data after workspace switch | Verify DB uses `@SingleIn(WorkspaceScope::class)` and is registered with `WorkspaceClosableRegistry` |
| iOS database path wrong | Use `getIosDatabasePath()`, not hardcoded paths |
| `Dispatchers.IO` crash in `iosMain` | Use `Dispatchers.Default` — the Native actual is internal; `Dispatchers.IO` only works in `commonMain` |
| `java.*` compile error in commonMain | Use KMP equivalent (kotlinx.datetime, etc.) |
| Room migration error | Bump `AmpairsWorkspaceDatabase.version`, add `WorkspaceMigrationNToM` built from the exported `M.json` `createSql`, register it in all 3 `DatabaseModule.*.kt` |
| `String.format()` compile error | Use string interpolation `"$value"` |
| `Response<T>.data` NPE | Always null-check; no `.success` property exists |
| Logger compile error | Use `w/e/i/d` not `warn/error`; 3-param signature |

---

## Backend Integration Reference

- **Endpoints**: `/api/v1/{resource}`
- **Headers**: `X-Workspace-ID` for multi-tenant context
- **Response wrapper**: `ApiResponse<T>` / `Response<T>` from `com.ampairs.common.model`
- **Auth**: JWT bearer token, auto-refresh via Ktor plugin
- **UID prefix examples**: `CUS` (customer), `PRD` (product), `ORD` (order), `INV` (invoice)

*Refer to main `/ampairs/CLAUDE.md` for backend guidelines.*

---

## Development Guidelines

- **Package naming**: `com.ampairs.{feature}.{layer}` (e.g., `com.ampairs.customer.data.api`)
- **API models**: Use `@SerialName("snake_case")` for backend field compatibility
- **No platform imports in commonMain**: If `java.*` or `android.*` appear → wrong file
- **Compile all targets frequently**: Don't wait until end of feature to test iOS/Desktop
- **KMP libraries only in version catalog**: Verify KMP support before adding dependency
- **WorkspaceScope vs AppScope**: Workspace-aware DBs = `@SingleIn(WorkspaceScope::class)`; cross-workspace singletons = `@SingleIn(AppScope::class)`
- **Money/locale formatting**: Render amounts with `formatMoney(amount, LocalAppLocale.current)` from `com.ampairs.common.locale` — never hardcode `₹`/`$` or call `toInr()`/`asRupee()` in UI. `LocalAppLocale` carries the workspace business currency (and timezone/date format), sourced per-workspace from `BusinessLocaleProvider` on `WorkspaceGraph` and provided in `AppNavigationNav3`. Storage/sync stay UTC; this is display-only. See `/cmp-practices` §12.