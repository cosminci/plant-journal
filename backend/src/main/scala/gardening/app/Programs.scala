package gardening.app

import gardening.adapters.file.FilePhotoContentStore
import gardening.adapters.http.*
import gardening.adapters.image.ImagePhotoThumbnailGenerator
import gardening.adapters.prometheus.*
import gardening.adapters.sqlite.*
import gardening.adapters.system.{SystemClock, UuidIdGenerator}
import gardening.capabilities.{ExclusiveLock, Logger}
import gardening.domain.plants.PlantStatus
import gardening.ports.*
import gardening.usecases.*
import gardening.usecases.PlantAttentionMonitor.StartAttentionResult
import io.prometheus.metrics.model.registry.PrometheusRegistry
import ox.*
import sttp.capabilities.WebSockets
import sttp.shared.Identity
import sttp.tapir.server.ServerEndpoint
import sttp.tapir.server.netty.sync.OxStreams

// Composition of adapters, usecases, and the refresh fiber into the use-case endpoints.
// $COVERAGE-OFF$
object Programs:

  def serverEndpoints(resources: AppResources, config: AppConfig, registry: PrometheusRegistry, feedHeartbeats: ConnectionHeartbeats)(using
      Ox
  )(using log: Logger): List[ServerEndpoint[OxStreams & WebSockets, Identity]] =
    val plantStore     = SqlitePlantStore.make(resources.transactor)
    val dormancyStore  = SqliteDormancyStore.make(resources.transactor)
    val photos         = SqlitePhotoStore.make(resources.transactor)
    val journal        = SqlitePhotoWriteJournal.make(resources.transactor)
    val operationStore = SqliteOperationStore.make(resources.transactor)
    val photoFiles     = FilePhotoContentStore.make(config.storage.photosDir)
    val substrateStore = SqliteSubstrateStore.make(resources.transactor)
    val pesticideStore = SqlitePesticideStore.make(resources.transactor)
    val plantLock      = ExclusiveLock.make()
    val thumbnails     = ImagePhotoThumbnailGenerator.make(config.photo.maxThumbnailSize)

    PhotoWriteReconciler.make(using photos, photoFiles, journal).reconcile().discard

    given plantsMetrics: PlantManagerMetricsApi = PrometheusPlantManagerMetrics.make(registry)
    given OperationLedgerMetricsApi             = PrometheusOperationLedgerMetrics.make(registry, plantsMetrics.incrementSubstrateComponent)
    given PlantAttentionMonitorMetricsApi       = PrometheusPlantAttentionMonitorMetrics.make(registry)
    given SubstrateCatalogMetricsApi            = PrometheusSubstrateCatalogMetrics.make(registry)
    given PesticideCatalogMetricsApi            = PrometheusPesticideCatalogMetrics.make(registry)

    val attention = PlantAttentionMonitor.make(config.attention.watering)(using plantStore, dormancyStore, SystemClock) match
      case StartAttentionResult.Started(monitor)   => monitor
      case StartAttentionResult.StartFailed(cause) => throw cause // scalafix:ok DisableSyntax.throw
    forkDiscard:
      val refreshes = Iterator.continually:
        sleep(config.attention.recomputeInterval)
        attention.refreshAll().discard
      refreshes.foreach(identity)
    val substrateCatalog   = SubstrateCatalog.make(using substrateStore, UuidIdGenerator)
    val pesticideCatalog   = PesticideCatalog.make(using pesticideStore, UuidIdGenerator)
    val referenceValidator = OperationReferenceValidator.make(using substrateCatalog, pesticideCatalog)
    val refreshAttention   = () => attention.refreshAll().discard
    val plants             = PlantManager.make(using plantStore, substrateCatalog, UuidIdGenerator, SystemClock, plantLock, refreshAttention)
    plants.list(PlantStatus.Active).discard
    plants.list(PlantStatus.Archived).discard
    val dormancy         = DormancyTracker.make(using dormancyStore, plantStore, UuidIdGenerator, SystemClock, plantLock, refreshAttention)
    val photoManager     = PhotoManager.make(using photos, photoFiles, journal, thumbnails, UuidIdGenerator, SystemClock)
    val operations       = OperationLedger.make(using operationStore, plantStore, referenceValidator, UuidIdGenerator, plantLock)
    val warmedSubstrates = substrateCatalog.tap(_.getSubstrateComponents.discard)
    val warmedPesticides = pesticideCatalog.tap(_.list.discard)
    PlantApi.serverEndpoints(using plants, dormancy) ++
      AttentionApi.serverEndpoints(using attention, feedHeartbeats) ++
      OperationApi.serverEndpoints(using operations) ++
      SubstrateApi.serverEndpoints(using warmedSubstrates) ++
      PhotoApi.serverEndpoints(config.photo.maxUploadSize)(using photoManager) ++
      PesticideApi.serverEndpoints(using warmedPesticides)
// $COVERAGE-ON$
