// Registered so browsers treat Printify as an installable app. It caches nothing: everything comes from the network.
self.addEventListener('install', () => self.skipWaiting());
self.addEventListener('activate', (e) => e.waitUntil(self.clients.claim()));
