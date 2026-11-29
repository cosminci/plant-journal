package gardening.adapters.prometheus

import io.prometheus.metrics.model.registry.PrometheusRegistry
import io.prometheus.metrics.model.snapshots.GaugeSnapshot
import munit.FunSuite

import java.nio.file.{Files, Path}
import scala.jdk.CollectionConverters.*

class PrometheusStorageMetricsSeamIntegrationTest extends FunSuite:
  test("should report measured sizes and omit unavailable storage samples"):
    val root     = Files.createTempDirectory(Path.of("target"), "storage-metrics-")
    val database = root.resolve("journal.db")
    val photos   = root.resolve("photos")
    val image    = photos.resolve("image.jpeg")
    val registry = new PrometheusRegistry
    PrometheusStorageMetrics.register(registry, database, photos)

    try
      assertEquals(scrapeMetricSamples(registry), Map.empty[String, Double])
      val _ = Files.writeString(database, "1234")
      val _ = Files.createDirectory(photos)
      assertEquals(scrapeMetricSamples(registry), Map("gardening_storage_db_bytes" -> 4.0, "gardening_storage_photos_bytes" -> 0.0))
      val _ = Files.writeString(image, "123")
      assertEquals(scrapeMetricSamples(registry), Map("gardening_storage_db_bytes" -> 4.0, "gardening_storage_photos_bytes" -> 3.0))
    finally
      List(image, photos, database, root).foreach: path =>
        val _ = Files.deleteIfExists(path)

  private def scrapeMetricSamples(registry: PrometheusRegistry) =
    registry.scrape().iterator().asScala.collect:
      case gauge: GaugeSnapshot =>
        gauge.getDataPoints.asScala.map(point => gauge.getMetadata.getName -> point.getValue)
    .flatten.toMap
