package gardening.adapters.http

import io.circe.Codec
import sttp.tapir.*
import sttp.tapir.generic.auto.*
import sttp.tapir.json.circe.*

final case class HealthResponse(status: String) derives Codec.AsObject

object HealthApi:

  val endpoint = sttp.tapir.endpoint.get.in("health").out(jsonBody[HealthResponse]).summary("Liveness probe")

  val serverEndpoint = endpoint.handleSuccess(_ => HealthResponse(status = "ok"))
