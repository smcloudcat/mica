export default function MicaMark({ small = false }: { small?: boolean }) {
  return (
    <span className={`mica-mark ${small ? "small" : ""}`}>
      <i />
      <i />
      <i />
    </span>
  );
}
