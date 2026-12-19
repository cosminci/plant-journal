package gardening.adapters.system

class UuidIdGeneratorSeamIntegrationTest extends munit.FunSuite:

  private val ids = UuidIdGenerator

  test("should produce a distinct id on each call"):
    assertNotEquals(ids.nextId(), ids.nextId())
