package gardening.app

import gardening.adapters.file.FilePhotoContentStore
import gardening.adapters.http.*
import gardening.adapters.image.ImagePhotoThumbnailGenerator
import gardening.adapters.prometheus.*
import gardening.adapters.sqlite.*
import gardening.adapters.system.{SystemClock, UuidIdGenerator}
import gardening.capabilities.Logger
import gardening.usecases.attention.*
import gardening.usecases.attention.PlantAttentionMonitor.StartAttentionResult
import gardening.usecases.operations.*
import gardening.usecases.pesticides.*
import gardening.usecases.photos.*
import gardening.usecases.plants.*
import gardening.usecases.substrates.*
import io.prometheus.metrics.model.registry.PrometheusRegistry
import ox.*
import ox.scheduling.{Schedule, repeat}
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
    val photoStore     = SqlitePhotoStore.make(resources.transactor)
    val journal        = SqlitePhotoWriteJournal.make(resources.transactor)
    val operationStore = SqliteOperationStore.make(resources.transactor)
    val photoFiles     = FilePhotoContentStore.make(config.storage.photosDir)
    val components     = SqliteSubstrateComponentStore.make(resources.transactor)
    val mixes          = SqliteSubstrateMixStore.make(resources.transactor)
    val pesticideStore = SqlitePesticideStore.make(resources.transactor)
    val thumbnails     = ImagePhotoThumbnailGenerator.make(config.photo.maxThumbnailSize)

    PhotoWriteReconciler.make(using photoStore, photoFiles, journal).reconcile().discard

    given plantsMetrics: PlantManagerMetricsApi = PrometheusPlantManagerMetrics.make(registry, plantStore)
    given OperationLedgerMetricsApi             = PrometheusOperationLedgerMetrics.make(registry, plantsMetrics.incrementSubstrateComponent)
    given PlantAttentionMonitorMetricsApi       = PrometheusPlantAttentionMonitorMetrics.make(registry)
    given SubstrateCatalogMetricsApi            = PrometheusSubstrateCatalogMetrics.make(registry)
    given PesticideCatalogMetricsApi            = PrometheusPesticideCatalogMetrics.make(registry)

    val attention = PlantAttentionMonitor.make(config.attention.watering)(using plantStore, dormancyStore, SystemClock) match
      case StartAttentionResult.Started(monitor)   => monitor
      case StartAttentionResult.StartFailed(cause) => throw cause // scalafix:ok DisableSyntax.throw
    forkDiscard:
      val interval = config.attention.recomputeInterval
      repeat(Schedule.fixedInterval(interval).withInitialDelay(interval)):
        attention.refreshAll().discard
    val substrateCatalog = SubstrateCatalog.make(using components, mixes, UuidIdGenerator)
    val pesticideCatalog = PesticideCatalog.make(using pesticideStore, UuidIdGenerator)
    val refreshAttention = () => attention.refreshAll().discard
    val plants           = PlantManager.make(using plantStore, dormancyStore, substrateCatalog, UuidIdGenerator, SystemClock, refreshAttention)
    val photos           = PhotoManager.make(using photoStore, photoFiles, journal, thumbnails, UuidIdGenerator, SystemClock)
    val operations       = OperationLedger.make(using operationStore, operationStore, substrateCatalog, pesticideCatalog, UuidIdGenerator)
    substrateCatalog.getSubstrateComponents.discard
    pesticideCatalog.list.discard
    PlantApi.serverEndpoints(using plants, plantStore) ++
      AttentionApi.serverEndpoints(using attention, feedHeartbeats) ++
      OperationApi.serverEndpoints(using operations) ++
      SubstrateApi.serverEndpoints(using substrateCatalog) ++
      PhotoApi.serverEndpoints(config.photo.maxUploadSize)(using photos) ++
      PesticideApi.serverEndpoints(using pesticideCatalog)
// $COVERAGE-ON$
