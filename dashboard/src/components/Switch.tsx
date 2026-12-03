export function Switch(props: {
  on: boolean;
  label: string;
  disabled?: boolean;
  onChange: (on: boolean) => void;
}) {
  return (
    <button
      type="button"
      role="switch"
      aria-checked={props.on}
      aria-label={props.label}
      className={`switch ${props.on ? "on" : ""}`}
      disabled={props.disabled}
      onClick={() => props.onChange(!props.on)}
    >
      <span className="knob" />
      <span className="switch-text">{props.on ? "On" : "Off"}</span>
    </button>
  );
}
