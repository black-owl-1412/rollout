import react from "@vitejs/plugin-react";
import { defineConfig } from "vitest/config";

// The dashboard imports the Node SDK's evaluator (../sdk-js/src) to explain who gets what, so the browser and the
// SDKs evaluate with the same code. In development, API calls go to the server on :8080.
export default defineConfig({
  plugins: [react()],
  base: "./",
  server: {
    fs: { allow: [".."] },
    proxy: { "/api": "http://localhost:8080" },
  },
  test: {
    environment: "jsdom",
    setupFiles: ["test/setup.ts"],
  },
});
