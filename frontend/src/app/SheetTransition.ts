export const waitForSheetTransition = () =>
  new Promise<void>((resolve) => {
    const duration = getComputedStyle(document.documentElement).getPropertyValue(
      "--sheet-transition-ms",
    );
    window.setTimeout(resolve, Number(duration || "180"));
  });
