import type * as Journal from "./Journal";

export interface PesticideClient {
  list(): Promise<Journal.CatalogReadResult<Journal.Pesticide>>;
  add(data: Journal.PesticideData): Promise<Journal.CatalogAddResult<Journal.Pesticide>>;
  edit(id: Journal.PesticideId, data: Journal.PesticideData): Promise<Journal.PesticideEditResult>;
  archive(id: Journal.PesticideId): Promise<Journal.PesticideArchiveResult>;
}
