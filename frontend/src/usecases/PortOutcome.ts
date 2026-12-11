export const runPortRequest = async <Result, Failure extends string>(
  request: () => Promise<Result>,
  failure: Failure,
): Promise<Result | { kind: Failure; reason: Error }> => {
  try {
    return await request();
  } catch (reason) {
    return { kind: failure, reason: new Error("Port request rejected", { cause: reason }) };
  }
};
