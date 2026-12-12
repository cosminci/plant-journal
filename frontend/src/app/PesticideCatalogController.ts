import type { Setter } from "solid-js";
import type * as Journal from "../domain/Journal";
import type { PesticideClient } from "../domain/PesticideCatalog";
import { appendEntry, replaceEntry } from "./CatalogSync";

export interface PesticideCatalogController {
  readonly add: (
    data: Journal.PesticideData,
  ) => Promise<Journal.CatalogAddResult<Journal.Pesticide>>;
  readonly edit: PesticideClient["edit"];
  readonly archive: PesticideClient["archive"];
}

export const createPesticideCatalogController = (
  getClient: () => PesticideClient,
  setPesticides: Setter<readonly Journal.Pesticide[]>,
): PesticideCatalogController => ({
  add: async (data) => {
    const result = await getClient().add(data);
    if (result.kind === "added") appendEntry(setPesticides, result.entry);
    return result;
  },

  edit: async (id, data) => {
    const result = await getClient().edit(id, data);
    if (result.kind === "edited")
      replaceEntry(setPesticides, id, (pesticide) => pesticide.id, result.entry);
    return result;
  },

  archive: async (id) => {
    const result = await getClient().archive(id);
    if (result.kind === "archived")
      replaceEntry(setPesticides, id, (pesticide) => pesticide.id, result.entry);
    return result;
  },
});
