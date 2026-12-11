import type * as Journal from "../domain/Journal";

interface WateringRow {
  readonly watering: Journal.WateringAttention;
}

const calculateTimeUntilWatering = (watering: Journal.WateringAttention): bigint | undefined =>
  watering.kind === "unavailable" ? undefined : watering.averageInterval - watering.elapsed;

const comparePlantAttention = (first: WateringRow, second: WateringRow) => {
  const firstTime = calculateTimeUntilWatering(first.watering);
  const secondTime = calculateTimeUntilWatering(second.watering);
  if (firstTime === undefined) return -Number(secondTime !== undefined);
  if (secondTime === undefined) return 1;
  return Number(firstTime > secondTime) - Number(firstTime < secondTime);
};

export const orderPlantAttention = <Row extends WateringRow>(rows: readonly Row[]): Row[] =>
  rows.toSorted(comparePlantAttention);
