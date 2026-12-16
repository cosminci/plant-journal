package gardening.app

import gardening.adapters.http.OpenApiDocs

import java.nio.file.Files
import java.nio.file.Path
import scala.util.chaining.*

// Build-time contract generator entry point.
// $COVERAGE-OFF$
object GenerateOpenApi:

  def main(args: Array[String]): Unit =
    val target = Path.of(args.headOption.getOrElse("../contract/openapi.yaml"))
    Option(target.getParent).foreach(parent => Files.createDirectories(parent).pipe(_ => ()))
    val _ = Files.writeString(target, OpenApiDocs.yaml)
// $COVERAGE-ON$
