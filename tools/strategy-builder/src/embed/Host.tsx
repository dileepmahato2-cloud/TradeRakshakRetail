import { useEffect, useRef } from 'react';
import { mountStrategyBuilder, type MountOptions } from './mount';

/**
 * React wrapper for host applications: <StrategyBuilderHost initialRoute="#paper" />.
 * Mounts once into its own isolated root; props are read on mount.
 */
export function StrategyBuilderHost(props: MountOptions & { className?: string; style?: React.CSSProperties }) {
  const ref = useRef<HTMLDivElement>(null);
  const { className, style, ...options } = props;
  useEffect(() => {
    if (!ref.current) return undefined;
    const m = mountStrategyBuilder(ref.current, options);
    return () => m.unmount();
  }, []); // eslint-disable-line react-hooks/exhaustive-deps
  return <div ref={ref} className={className} style={style} />;
}
