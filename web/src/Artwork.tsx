import type { CSSProperties } from 'react';

// Generated background images are independent from the vector foregrounds.
// IconOven Stroke icons: https://iconoven.com/licence/icons
// MIT license in public/artwork/ICONOVEN-LICENSE.txt.
const designs = {
  'after-hours': { icon: 'saxophone', ink: '#F9F9F4', shadow: '#142A2681' },
  'between-the-lines': { icon: 'book-open', ink: '#29382C', shadow: '#18302C81' },
  'sunday-stand-up': { icon: 'microphone', ink: '#29382C', shadow: '#23393681' },
  'resonance': { icon: 'waveform', ink: '#DB9777', shadow: '#944F4D87' },
  'slowing-down': { icon: 'hourglass', ink: '#29382C', shadow: '#1739346E' },
  'golden-hour': { icon: 'guitar', ink: '#F9F9F4', shadow: '#75403D87' },
} as const;

type DesignKey = keyof typeof designs;
const categoryDesign: Record<string, DesignKey> = {
  Music: 'after-hours',
  Theatre: 'between-the-lines',
  Comedy: 'sunday-stand-up',
  Talks: 'slowing-down',
};

export function Artwork({ artworkKey, category, className = '' }: {
  artworkKey?: string;
  category?: string;
  className?: string;
}) {
  const key = artworkKey && Object.hasOwn(designs, artworkKey)
    ? artworkKey as DesignKey
    : category && Object.hasOwn(categoryDesign, category)
      ? categoryDesign[category]
      : undefined;
  const design = key ? designs[key] : undefined;
  const style = design ? {
    '--artwork-ink': design.ink,
    '--artwork-mask': "url('/artwork/" + design.icon + ".svg')",
    '--artwork-shadow': design.shadow,
  } as CSSProperties : undefined;

  return (
    <div className={'artwork artwork-' + (key || 'default') + ' ' + className} style={style} aria-hidden="true">
      {key && <>
        <img className="artwork-background" src={'/artwork/' + key + '.jpg'} alt="" decoding="async" loading={className === 'feature-art' ? 'eager' : 'lazy'} />
        <span className="artwork-icon-depth"><span className="artwork-icon" /></span>
      </>}
    </div>
  );
}
