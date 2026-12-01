(() => {
  try {
    const mode = window.localStorage.getItem("press.theme.mode");
    const root = document.documentElement;
    if (mode === "light" || mode === "dark") {
      root.setAttribute("data-theme", mode);
      root.setAttribute("data-theme-preference", mode);
      root.setAttribute("data-resolved-theme", mode);
    } else {
      root.removeAttribute("data-theme");
      root.setAttribute("data-theme-preference", "system");
      const prefersDark =
        typeof window.matchMedia === "function" &&
        window.matchMedia("(prefers-color-scheme: dark)").matches;
      root.setAttribute("data-resolved-theme", prefersDark ? "dark" : "light");
    }
  } catch (_err) {
    // Ignore storage access errors in restricted environments.
  }
})();
