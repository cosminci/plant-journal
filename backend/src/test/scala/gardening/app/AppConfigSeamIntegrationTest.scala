package gardening.app

import munit.FunSuite
import pureconfig.ConfigSource
import pureconfig.error.{ConfigReaderFailures, ConvertFailure}

import scala.concurrent.duration.*

class AppConfigSeamIntegrationTest extends FunSuite:
  test("should load the default configuration"):
    assertEquals(AppConfig.load().attention.recomputeInterval, 30.seconds)

  test("should accept a history size equal to the minimum sample count"):
    val result = loadWith("attention.watering.history-size = 5")

    assertEquals(result.map(config => config.attention.watering.historySize: Int), Right(5))

  test("should reject a history size below the minimum sample count"):
    val result = loadWith("attention.watering.history-size = 4")

    assertEquals(descriptions(result), List("gardening.attention.watering.history-size (4) must be >= min-sample-count (5)"))

  test("should reject a minimum sample count of one"):
    val result = loadWith("attention.watering.min-sample-count = 1\n gardening.attention.watering.history-size = 20")

    assertEquals(failures(result).map(_.path), List("gardening.attention.watering.min-sample-count"))

  List(
    "attention.watering.overdue-grace-period" -> "0s",
    "attention.recompute-interval"            -> "0s",
    "photo.max-upload-size"                   -> "0B",
    "photo.max-thumbnail-size"                -> "0B"
  ).foreach: (field, invalidValue) =>
    test(s"should reject zero for $field"):
      val result = loadWith(s"$field = $invalidValue")

      val problems = descriptions(result)
      assertEquals(problems.map(_.split(" \\(", 2).headOption), List(Some(s"gardening.$field")))
      assert(problems.forall(_.endsWith("must be greater than zero")))

  private def loadWith(setting: String) =
    ConfigSource.string(s"gardening.$setting")
      .withFallback(ConfigSource.string("gardening.attention.watering.min-sample-count = 5"))
      .withFallback(ConfigSource.default).at("gardening").load[AppConfig]

  private def descriptions(result: Either[ConfigReaderFailures, AppConfig]): List[String] =
    failures(result).map(_.reason.description)

  private def failures(result: Either[ConfigReaderFailures, AppConfig]): List[ConvertFailure] =
    result match
      case Left(errors)  => errors.toList.collect { case failure: ConvertFailure => failure }
      case Right(config) => fail(s"expected configuration failure, got $config")
