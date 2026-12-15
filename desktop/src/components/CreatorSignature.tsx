import { api } from "../api";

interface CreatorSignatureProps {
  compact?: boolean;
}

/**
 * Mandatory creator branding preserved verbatim across all languages and releases:
 * "Made with ❤️ by Justin" with "Justin" opening https://github.com/astronyd on explicit click.
 */
export function CreatorSignature({ compact = false }: CreatorSignatureProps) {
  const handleOpen = () => {
    void api.openExternalUrl("https://github.com/astronyd");
  };

  return (
    <p
      className={`select-none text-slate-400 ${compact ? "text-[11px]" : "text-sm"}`}
      data-testid="creator-signature"
    >
      Made with <span className="text-rose-500" aria-label="love">❤️</span> by{" "}
      <button
        type="button"
        onClick={handleOpen}
        title="https://github.com/astronyd"
        className="cursor-pointer font-medium text-violet-300 underline-offset-4 transition-colors hover:text-sky-300 hover:underline focus:outline-none focus-visible:ring-2 focus-visible:ring-violet-400 rounded-sm"
      >
        Justin
      </button>
    </p>
  );
}
