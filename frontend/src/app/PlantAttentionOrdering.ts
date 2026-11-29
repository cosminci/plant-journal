import type * as Journal from "../domain/Journal";

const calculateTimeUntilWatering = (watering: Journal.WateringAttention): bigint | undefined =>
  watering.kind === "unavailable" ? undefined : watering.averageInterval - watering.elapsed;

const comparePlantAttention = (first: Journal.PlantAttention, second: Journal.PlantAttention) => {
  const firstTime = calculateTimeUntilWatering(first.watering);
  const secondTime = calculateTimeUntilWatering(second.watering);
  if (firstTime === undefined) return -Number(secondTime !== undefined);
  if (secondTime === undefined) return 1;
  return Number(firstTime > secondTime) - Number(firstTime < secondTime);
};

export const orderPlantAttention = <A extends Journal.PlantAttention>(plants: readonly A[]): A[] =>
  plants.toSorted(comparePlantAttention);
