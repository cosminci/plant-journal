package gardening.adapters.prometheus

import gardening.capabilities.Clock
import gardening.ports.AttentionFeedMetricsApi
import io.prometheus.metrics.core.metrics.GaugeWithCallback
import io.prometheus.metrics.model.registry.PrometheusRegistry
import ox.discard

import java.time.{Duration as JavaDuration, Instant}
import java.util.UUID
import java.util.concurrent.atomic.AtomicReference
import scala.concurrent.duration.FiniteDuration

object PrometheusAttentionFeedMetrics:

  def make(registry: PrometheusRegistry, staleness: FiniteDuration)(using clock: Clock): AttentionFeedMetricsApi =
    val metrics = new LivePrometheusAttentionFeedMetrics(staleness)
    GaugeWithCallback
      .builder()
      .name("gardening_attention_feed_connections")
      .help("Open plant-attention WebSocket connections, tracked by heartbeat so a missed close can't leak the count")
      .callback(cb => cb.call(metrics.liveCount.toDouble))
      .register(registry)
      .discard
    metrics

  final private class LivePrometheusAttentionFeedMetrics(staleness: FiniteDuration)(using clock: Clock) extends AttentionFeedMetricsApi:
    private val lastSeen   = AtomicReference(Map.empty[UUID, Instant])
    private val staleAfter = JavaDuration.ofNanos(staleness.toNanos)

    override def touch(connection: UUID): Unit = lastSeen.updateAndGet(_.updated(connection, clock.now())).discard

    override def remove(connection: UUID): Unit = lastSeen.updateAndGet(_ - connection).discard

    def liveCount: Int =
      lastSeen.updateAndGet(seen => seen.filter((_, at) => JavaDuration.between(at, clock.now()).compareTo(staleAfter) <= 0)).size
