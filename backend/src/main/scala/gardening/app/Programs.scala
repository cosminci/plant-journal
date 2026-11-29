package gardening.app

import gardening.adapters.sqlite.{SqliteDormancyStore, SqliteOperationStore, SqlitePesticideStore, SqlitePhotoStore, SqlitePhotoWriteJournal, SqlitePlantStore, SqliteSubstrateStore}
import gardening.adapters.prometheus.*
import gardening.adapters.file.FilePhotoContentStore
import gardening.adapters.system.{SystemClock, UuidIdGenerator}
import gardening.capabilities.{Logger, PlantUpdateLock}
import gardening.usecases.PlantAttentionMonitor
import gardening.ports.PlantAttentionMonitorMetricsApi
import gardening.usecases.OperationLedger
import gardening.ports.OperationLedgerMetricsApi
import gardening.usecases.PesticideCatalog
import gardening.ports.PesticideCatalogMetricsApi
import gardening.usecases.PlantManager
import gardening.usecases.{PhotoManager, PhotoThumbnailGenerator, PhotoWriteRecovery}
import gardening.ports.PlantManagerMetricsApi
import gardening.usecases.SubstrateCatalog
import gardening.ports.SubstrateCatalogMetricsApi
import io.prometheus.metrics.model.registry.PrometheusRegistry
import ox.{Ox, discard, forkDiscard, sleep}
import scala.util.chaining.scalaUtilChainingOps

final case class Programs(
    plants: PlantManager,
    photos: PhotoManager,
    operations: OperationLedger,
    plantAttentionMonitor: PlantAttentionMonitor,
    substrateCatalog: SubstrateCatalog,
    pesticideCatalog: PesticideCatalog
)

object Programs:

  def make(resources: AppResources, config: AppConfig, registry: PrometheusRegistry)(using Ox)(using log: Logger): Programs =
    val plantStore         = SqlitePlantStore.make(resources.transactor)
    val dormancyStore      = SqliteDormancyStore.make(resources.transactor)
    val photoStore         = SqlitePhotoStore.make(resources.transactor)
    val photoWriteJournal  = SqlitePhotoWriteJournal.make(resources.transactor)
    val operationStore     = SqliteOperationStore.make(resources.transactor)
    val contentStore       = FilePhotoContentStore.make(config.storage.photosDir)
    val substrateStore     = SqliteSubstrateStore.make(resources.transactor)
    val pesticideStore     = SqlitePesticideStore.make(resources.transactor)
    val plantLock          = PlantUpdateLock.make
    val thumbnailGenerator = PhotoThumbnailGenerator.make(config.photo.maxThumbnailSize)

    PhotoWriteRecovery.make(using photoStore, contentStore, photoWriteJournal).reconcile()

    val (plantsMetrics, substrateComponentUsageTotal) = PrometheusPlantManagerMetrics.make(registry)
    given PlantManagerMetricsApi                      = plantsMetrics
    given OperationLedgerMetricsApi                   = PrometheusOperationLedgerMetrics.make(registry, substrateComponentUsageTotal)
    given PlantAttentionMonitorMetricsApi             = PrometheusPlantAttentionMonitorMetrics.make(registry)
    given SubstrateCatalogMetricsApi                  = PrometheusSubstrateCatalogMetrics.make(registry)
    given PesticideCatalogMetricsApi                  = PrometheusPesticideCatalogMetrics.make(registry)

    val attention = PlantAttentionMonitor.make(config.attention.watering)(using plantStore, dormancyStore, SystemClock)
    forkDiscard:
      Iterator.continually { sleep(config.attention.recomputeInterval); attention.refreshAll.discard }.foreach(identity)
    val plants =
      PlantManager.make(using plantStore, dormancyStore, substrateStore, UuidIdGenerator, SystemClock, plantLock, () => attention.refreshAll.discard)
    plants.warmDisplayNames()
    Programs(
      plants,
      PhotoManager.make(using photoStore, contentStore, photoWriteJournal, thumbnailGenerator, UuidIdGenerator, SystemClock),
      OperationLedger.make(using operationStore, plantStore, substrateStore, pesticideStore, UuidIdGenerator, plantLock),
      attention,
      SubstrateCatalog.make(using substrateStore, UuidIdGenerator).tap(_.warmDisplayNames()),
      PesticideCatalog.make(using pesticideStore, UuidIdGenerator).tap(_.warmDisplayNames())
    )
