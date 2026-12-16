package gardening.adapters.prometheus

import io.prometheus.metrics.core.metrics.GaugeWithCallback
import io.prometheus.metrics.model.registry.PrometheusRegistry
import ox.discard

import java.nio.file.Files
import java.nio.file.Path
import scala.util.Try
import scala.util.Using

object PrometheusStorageMetrics:

  def register(registry: PrometheusRegistry, dbPath: Path, photosDir: Path): Unit =
    GaugeWithCallback
      .builder()
      .name("gardening_storage_db_bytes")
      .help("SQLite journal database file size on disk")
      .callback(cb => Try(Files.size(dbPath).toDouble).foreach(cb.call(_)))
      .register(registry)
      .discard
    GaugeWithCallback
      .builder()
      .name("gardening_storage_photos_bytes")
      .help("Photo content storage size on disk")
      .callback(cb => Try(measureDirectoryBytes(photosDir)).foreach(cb.call(_)))
      .register(registry)
      .discard

  private def measureDirectoryBytes(dir: Path) =
    Using.resource(Files.find(dir, Int.MaxValue, (_, attributes) => attributes.isRegularFile))(_.mapToLong(Files.size).sum().toDouble)
