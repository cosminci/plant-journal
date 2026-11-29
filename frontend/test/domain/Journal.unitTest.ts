import { expect, it } from "vitest";
import { positiveInt } from "../../src/domain/Journal";

it.each([0, -1, 1.5])("positiveInt should reject %s", (value) => {
  expect(() => positiveInt(value)).toThrow(new RangeError("invalid positive integer"));
});
