package gardening.adapters.system

import gardening.capabilities.IdGenerator

class UuidIdGeneratorSeamIntegrationTest extends munit.FunSuite:

  private val idGenerator: IdGenerator = UuidIdGenerator

  test("should produce a distinct id on each call"):
    assertNotEquals(idGenerator.nextId(), idGenerator.nextId())
