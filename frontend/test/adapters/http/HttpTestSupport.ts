import { once } from "node:events";
import { createServer } from "node:http";

export const buildJsonResponse = (body: unknown, status = 200) =>
  new Response(JSON.stringify(body), {
    status,
    headers: { "Content-Type": "application/json" },
  });

export const stubHttpResponses = (
  responses: (Response | Error)[],
  requests: Request[] = [],
): ((request: Request) => Promise<Response>) => {
  return async (request) => {
    requests.push(request);
    const response = responses.shift();
    if (response instanceof Error) throw response;
    if (response === undefined) throw new Error("unexpected request");

    const body = Buffer.from(await response.arrayBuffer());
    const server = createServer((incoming, outgoing) => {
      incoming.resume();
      outgoing.writeHead(response.status, Object.fromEntries(response.headers)).end(body);
    });
    server.listen(0, "127.0.0.1");
    try {
      await once(server, "listening");
      const address = server.address();
      if (address === null || typeof address === "string") throw new Error("missing test port");
      const { pathname, search } = new URL(request.url);
      const url = `http://127.0.0.1:${String(address.port)}${pathname}${search}`;
      const received = await fetch(new Request(url, request.clone()));
      await received.clone().arrayBuffer();
      return received;
    } finally {
      server.closeAllConnections();
      server.close();
    }
  };
};
