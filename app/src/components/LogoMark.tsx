/** The Dalw bucket (assets/brand/app-icon.svg). `glass="indigo"` keeps its name from upstream: the mark for light surfaces. */
export function LogoMark({ size = 22, glass = "white" }: { size?: number; glass?: "white" | "indigo" }) {
  const body = glass === "white" ? "#fff" : "#0f6e84";
  const arrow = glass === "white" ? "#0f6e84" : "#fff";
  return (
    <svg width={size} height={size} viewBox="8 14 84 84" fill="none" aria-hidden="true" className="logo-mark">
      <path d="M22,46C22,12 78,12 78,46" stroke={body} strokeWidth="5" strokeLinecap="round" />
      <path fill={body} d="M16,46H84L76,88C75.4,91.4 73,94 69,94H31C27,94 24.6,91.4 24,88Z" />
      <rect x="12" y="38" width="76" height="13" rx="4" fill="#F0B45C" />
      <path d="M50,58V81M39.5,71L50,81.5 60.5,71" stroke={arrow} strokeWidth="6.5" strokeLinecap="round" strokeLinejoin="round" />
    </svg>
  );
}

/** Mark on the brand-coloured rounded tile (reads the same in both themes). */
export function BrandTile({ size = 28 }: { size?: number }) {
  return (
    <span className="brand-tile" style={{ width: size, height: size, borderRadius: size * 0.26 }}>
      <LogoMark size={Math.round(size * 0.74)} />
    </span>
  );
}
