import { Ionicons } from '@expo/vector-icons';
import { Pressable, StyleSheet, Text } from 'react-native';
import { CourseAdminError } from './courseAdmin';

export function messageOf(error: unknown) {
  if (error instanceof CourseAdminError) return error.message;
  if (error instanceof Error && error.name === 'Error') return error.message;
  return 'No se pudo conectar con el servidor. Inténtalo de nuevo.';
}

export function AdminButton({ label, onPress, icon, selected, secondary, disabled, danger }: {
  label: string;
  onPress: () => void;
  icon?: keyof typeof Ionicons.glyphMap;
  selected?: boolean;
  secondary?: boolean;
  disabled?: boolean;
  danger?: boolean;
}) {
  const color = secondary ? (danger ? '#A3213D' : '#6428CC') : '#FFFFFF';
  return (
    <Pressable accessibilityRole="button" accessibilityState={{ selected, disabled }} disabled={disabled}
      onPress={onPress} style={({ pressed }) => [styles.button, secondary && styles.secondary, selected && styles.selected,
        disabled && styles.disabled, pressed && styles.pressed]}>
      {icon && <Ionicons name={icon} size={17} color={color} />}
      <Text style={[styles.buttonText, { color }]}>{label}</Text>
    </Pressable>
  );
}

const styles = StyleSheet.create({
  button: { minHeight: 40, flexDirection: 'row', justifyContent: 'center', alignItems: 'center', gap: 6,
    paddingHorizontal: 12, paddingVertical: 8, borderRadius: 8, backgroundColor: '#6428CC', borderWidth: 1, borderColor: '#6428CC' },
  secondary: { backgroundColor: '#FFFFFF', borderColor: '#DCCDF2' },
  selected: { backgroundColor: '#EEE3FB', borderColor: '#A77CDE' },
  disabled: { opacity: 0.55 },
  pressed: { opacity: 0.78 },
  buttonText: { fontWeight: '700', fontSize: 13 },
});
