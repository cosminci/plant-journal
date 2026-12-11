package gardening.adapters.system

import gardening.capabilities.IdGenerator

class UuidIdGeneratorSeamIntegrationTest extends munit.FunSuite:

  private val ids: IdGenerator = UuidIdGenerator

  test("should produce a distinct id on each call"):
    assertNotEquals(ids.nextId(), ids.nextId())
