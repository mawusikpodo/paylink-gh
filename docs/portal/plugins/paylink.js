// Redocly plugin for the developer portal (#32): the specs in docs/api describe each service as it
// runs behind the gateway; the portal shows them as a client sees them through it.
const GATEWAY = { url: 'http://localhost:8080/api/v1', description: 'Local gateway (api-gateway on port 8080)' };

export default function paylinkPortal() {
  return {
    id: 'paylink',
    decorators: {
      oas3: {
        // Requests go through the gateway, which adds the /api/v1 prefix.
        'gateway-server': () => ({
          Root: {
            leave(root) {
              root.servers = [GATEWAY];
            },
          },
        }),
        // /internal/** is never routed by the gateway: leave it out, with any tag only it used.
        'drop-internal': () => ({
          Root: {
            leave(root) {
              const used = new Set();
              for (const path of Object.keys(root.paths ?? {})) {
                if (path.startsWith('/internal')) {
                  delete root.paths[path];
                  continue;
                }
                for (const operation of Object.values(root.paths[path])) {
                  for (const tag of operation?.tags ?? []) used.add(tag);
                }
              }
              if (root.tags) root.tags = root.tags.filter((tag) => used.has(tag.name));
            },
          },
        }),
      },
    },
  };
}
