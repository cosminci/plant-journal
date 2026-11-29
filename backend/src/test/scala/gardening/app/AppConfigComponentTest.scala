package gardening.app

import munit.FunSuite
import pureconfig.ConfigSource

class AppConfigComponentTest extends FunSuite:
  test("should load the default configuration"):
    assert(AppConfig.load().attention.recomputeInterval.length > 0)

  List(
    "attention.watering.min-sample-count"     -> "1",
    "attention.watering.history-size"         -> "4",
    "attention.watering.overdue-grace-period" -> "0s",
    "attention.recompute-interval"            -> "0s",
    "photo.max-upload-size"                   -> "0B",
    "photo.max-thumbnail-size"                -> "0B"
  ).foreach: (field, invalidValue) =>
    test(s"should reject an invalid $field"):
      val result = ConfigSource.string(s"gardening.$field = $invalidValue").withFallback(ConfigSource.default).at("gardening").load[AppConfig]

      result match
        case Left(failures) => assert(failures.toString.contains(s"gardening.$field"))
        case Right(_)       => fail(s"expected invalid $field")
