package gardening.adapters.http

import cats.syntax.eq.*
import cats.syntax.option.*
import gardening.domain.*
import io.circe.derivation.{Configuration as CirceConfiguration, ConfiguredCodec}
import io.circe.{Codec, Decoder, Encoder}
import io.github.iltotore.iron.*
import io.github.iltotore.iron.constraint.numeric.Interval
import sttp.tapir.*
import sttp.tapir.generic.Configuration as TapirConfiguration
import sttp.tapir.generic.auto.*

import java.util.Locale
import scala.deriving.Mirror

private[http] object Codecs:

  given CirceConfiguration =
    buildCirceConfiguration(encodeFieldName)

  given TapirConfiguration =
    buildTapirConfiguration(encodeFieldName)

  val pesticideCirceConfiguration: CirceConfiguration = buildCirceConfiguration(encodePesticideFieldName)
  val pesticideTapirConfiguration: TapirConfiguration = buildTapirConfiguration(encodePesticideFieldName)

  private def buildCirceConfiguration(fieldName: String => String): CirceConfiguration =
    CirceConfiguration.default
      .withTransformMemberNames(fieldName)
      .withTransformConstructorNames(lowerCamel)
      .withDiscriminator("kind")

  private def buildTapirConfiguration(fieldName: String => String): TapirConfiguration =
    TapirConfiguration.default.copy(
      toEncodedName = fieldName,
      discriminator = "kind".some,
      toDiscriminatorValue = name => lowerCamel(name.fullName.split('.').last.stripSuffix("$"))
    )

  // No endpoint accepts a PlantId in a request body, so this Decoder branch is never invoked.
  // $COVERAGE-OFF$
  given Codec[PlantId] = Codec.from(Decoder.decodeString.map(PlantId.apply), Encoder.encodeString.contramap(_.value))
  // $COVERAGE-ON$
  given Codec[SubstrateComponentId] = Codec.from(
    Decoder.decodeString.emap(value => SubstrateComponentId.parse(value).toRight(s"invalid substrate component id: $value")),
    Encoder.encodeString.contramap(_.value.toString)
  )
  given Codec[Percentage] = Codec.from(
    Decoder.decodeInt.emap(value => value.refineOption[Interval.Closed[1, 100]].toRight(s"invalid share: $value")),
    Encoder.encodeInt.contramap(value => value)
  )
  inline given productCodec[A](using Mirror.ProductOf[A]): Codec.AsObject[A] = ConfiguredCodec.derived
  given Codec[Substrate]                                                     = Codec.from(
    Decoder.decodeList[SubstratePart].emap(parts => Substrate.of(parts).left.map(_.productPrefix)),
    Encoder.encodeList[SubstratePart].contramap(_.parts)
  )

  given Schema[PlantId] = Schema.string
  // JSON bodies use Circe; Tapir does not invoke this identifier schema mapping at runtime.
  // $COVERAGE-OFF$
  given Schema[SubstrateComponentId] = Schema.string.map(SubstrateComponentId.parse)(_.value.toString).format("uuid")
  // $COVERAGE-ON$
  // value => value is identity (nothing to verify); the forward function only re-derives a Schema
  // `.default` value for docs, which none of these schemas set, so it's unreachable either way.
  // $COVERAGE-OFF$
  given Schema[Percentage] = Schema.schemaForInt
    .validate(Validator.min(1).and(Validator.max(100)))
    .map(_.refineOption[Interval.Closed[1, 100]])(value => value)
  // $COVERAGE-ON$
  given Schema[Substrate] = summon[Schema[List[SubstratePart]]]
    .validate(Validator.minSize(1))
    // Only re-derives a Schema `.default` value for docs; none of these schemas set one, so this is unreachable.
    // $COVERAGE-OFF$
    .map(parts => Substrate.of(parts).toOption)(_.parts)
  // $COVERAGE-ON$

  inline def enumSchema[A <: Product]: Schema[A] =
    val encode: A => String = value => lowerCamel(value.productPrefix)
    Schema.derivedEnumeration[A].apply(encode = encode.some)

  def enumName[A <: Product](value: A): String = lowerCamel(value.productPrefix)

  private def encodeFieldName(name: String) =
    name match
      case "maybeNickname"            => "nickname"
      case "maybeNote"                => "notes"
      case "maybeEndedAt"             => "endedAt"
      case "maybeInfo"                => "info"
      case "maybeNotes"               => "notes"
      case "maybeElapsed" | "elapsed" => "elapsedMillis"
      case "averageInterval"          => "averageIntervalMillis"
      case _                          => name

  def lowerCamel(name: String): String = name.substring(0, 1).toLowerCase(Locale.ROOT) + name.substring(1)

  private def encodePesticideFieldName(name: String): String =
    if name === "kind" then "type" else encodeFieldName(name)
