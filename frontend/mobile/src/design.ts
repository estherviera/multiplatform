import { Platform, StyleSheet } from 'react-native';

export const color = {
  canvas: '#F6F5EE',
  paper: '#FFFFFF',
  ink: '#182D27',
  muted: '#4D6159',
  accent: '#145344',
  deep: '#102F28',
  tint: '#E4EDE6',
  rule: '#C9D3CA',
  outline: '#798D82',
  onDark: '#D5E4DB',
  gold: '#F3CB70',
  danger: '#9B2B38',
  errorTint: '#F9E9EA',
  scrim: '#102F28AA',
};

export const displayFont = Platform.select({ web: 'Georgia, serif', ios: 'Georgia', default: 'serif' });

export const ui = StyleSheet.create({
  input: {
    minHeight: 48, borderWidth: 1, borderColor: color.outline, borderRadius: 5,
    backgroundColor: color.paper, color: color.ink, fontSize: 16, paddingHorizontal: 12, paddingVertical: 8,
  },
  press: { opacity: 0.78 },
  disabled: { opacity: 0.58 },
});
