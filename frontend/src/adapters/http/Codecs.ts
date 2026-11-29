import type { components } from "@contract";
import * as Journal from "../../domain/Journal";

type WireSubstrate = components["schemas"]["SubstratePart"][];

export const fromWireSubstrate = (value: WireSubstrate): Journal.Substrate =>
  Journal.makeSubstrate(
    value.map((part) => ({
      component: Journal.parseSubstrateComponentId(part.componentId),
      share: Journal.parsePercentage(part.share),
    })),
  );

export const toWireSubstrate = (value: Journal.Substrate): WireSubstrate =>
  value.map((part) => ({ componentId: part.component, share: part.share }));
