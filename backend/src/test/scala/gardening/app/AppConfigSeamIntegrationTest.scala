package gardening.app

import cats.syntax.either.*
import cats.syntax.option.*
import munit.FunSuite
import pureconfig.ConfigSource
import pureconfig.error.ConfigReaderFailures
import pureconfig.error.ConvertFailure

import scala.concurrent.duration.*

class AppConfigSeamIntegrationTest extends FunSuite:
  test("should load the default configuration"):
    assertEquals(AppConfig.load().attention.recomputeInterval, 30.seconds)

  test("should accept a history size equal to the minimum sample count"):
    val configResult = loadWith("attention.watering.history-size = 5")

    assertEquals(configResult.map(config => config.attention.watering.historySize: Int), 5.asRight)

  test("should reject a history size below the minimum sample count"):
    val configResult = loadWith("attention.watering.history-size = 4")

    assertEquals(describeConfigFailures(configResult), List("gardening.attention.watering.history-size (4) must be >= min-sample-count (5)"))

  test("should reject a minimum sample count of one"):
    val configResult = loadWith("attention.watering.min-sample-count = 1\n gardening.attention.watering.history-size = 20")

    assertEquals(extractConversionFailures(configResult).map(_.path), List("gardening.attention.watering.min-sample-count"))

  List(
    "attention.watering.overdue-grace-period" -> "0s",
    "attention.recompute-interval"            -> "0s",
    "photo.max-upload-size"                   -> "0B",
    "photo.max-thumbnail-size"                -> "0B"
  ).foreach: (field, invalidValue) =>
    test(s"should reject zero for $field"):
      val configResult = loadWith(s"$field = $invalidValue")

      val problems = describeConfigFailures(configResult)
      assertEquals(problems.map(_.split(" \\(", 2).headOption), List(s"gardening.$field".some))
      assert(problems.forall(_.endsWith("must be greater than zero")))

  private def loadWith(setting: String) =
    ConfigSource.string(s"gardening.$setting")
      .withFallback(ConfigSource.string("gardening.attention.watering.min-sample-count = 5"))
      .withFallback(ConfigSource.default).at("gardening").load[AppConfig]

  private def describeConfigFailures(configResult: Either[ConfigReaderFailures, AppConfig]) =
    extractConversionFailures(configResult).map(_.reason.description)

  private def extractConversionFailures(configResult: Either[ConfigReaderFailures, AppConfig]) =
    configResult match
      case Left(errors)  => errors.toList.collect { case failure: ConvertFailure => failure }
      case Right(config) => fail(s"expected configuration failure, got $config")
