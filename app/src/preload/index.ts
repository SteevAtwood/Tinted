// The preload is the only bridge between the renderer and the main process. It exposes a narrow,
// whitelisted API through contextBridge. Phase 0 has no IPC yet; channels arrive with the pill
// states in Phase 4.
export {};
