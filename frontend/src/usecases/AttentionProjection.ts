import type * as Journal from "../domain/Journal";

export const isAttentionProjectionValid = (
  projection: Journal.AttentionProjection,
  activeIds: ReadonlySet<Journal.PlantId>,
  recentlyArchived: ReadonlySet<Journal.PlantId>,
): boolean => {
  const samples = projection.plants;
  const uniquePlants = new Set(samples.map((sample) => sample.plant));
  if (samples.length !== uniquePlants.size) return false;
  return samples.every(
    (sample) => recentlyArchived.has(sample.plant) || activeIds.has(sample.plant),
  );
};
