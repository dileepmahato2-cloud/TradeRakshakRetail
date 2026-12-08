// Production build embedded in Spring Boot JAR — same origin, no proxy needed
export const environment = {
  production: true,
  apiUrl: '/api',
  // Uploaded Stock Details: background refresh of the table. Market open (09:15-15:30 IST on
  // a trading day, as the server reports it) and closed. Paused while the browser tab is hidden.
  uploadedTableRefreshSec: { marketOpen: 60, marketClosed: 300 }
};
