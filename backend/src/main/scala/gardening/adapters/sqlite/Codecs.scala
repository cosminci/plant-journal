package gardening.adapters.sqlite

import cats.syntax.either.*
import com.augustnagro.magnum.DbCodec
import gardening.domain.*
import gardening.domain.plants.PlantStatus
import io.circe.{Codec, Decoder, Encoder}
import io.github.iltotore.iron.*
import io.github.iltotore.iron.constraint.numeric.Interval

import java.time.Instant
import scala.util.Try

private[sqlite] object Codecs:

  given DbCodec[PlantId] = DbCodec[String].biMap(
    value => PlantId(decodeOrThrowCorruption(Option(value).toRight(RuntimeException("missing stored plant id")))),
    _.value
  )

  given DbCodec[PlantStatus] = DbCodec[String].biMap(PlantStatus.valueOf, _.productPrefix)

  given storedInstant: DbCodec[Instant] = DbCodec[String].biMap(
    value => decodeOrThrowCorruption(Try(Instant.parse(value)).toEither.leftMap(RuntimeException(s"invalid stored timestamp: $value", _))),
    sqliteInstant.format
  )

  given Codec[SubstrateComponentId] = Codec.from(
    Decoder.decodeString.emap(value => SubstrateComponentId.parse(value).toRight(s"invalid component id: $value")),
    Encoder.encodeString.contramap(_.value.toString)
  )

  given Codec[Percentage] = Codec.from(
    Decoder.decodeInt.emap(value => value.refineOption[Interval.Closed[1, 100]].toRight(s"invalid share: $value")),
    Encoder.encodeInt.contramap(value => value: Int)
  )

  given Decoder[SubstratePart] =
    Decoder.forProduct2("component", "share")(SubstratePart.apply)

  given Encoder[SubstratePart] =
    Encoder.forProduct2("component", "share")(part => (part.componentId, part.share))

  given Decoder[Substrate] =
    Decoder.decodeList[SubstratePart].emap(parts => Substrate.of(parts).leftMap(_.productPrefix))

  given Encoder[Substrate] =
    Encoder.encodeList[SubstratePart].contramap(_.parts)
