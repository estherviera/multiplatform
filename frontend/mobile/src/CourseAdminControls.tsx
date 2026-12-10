import { Ionicons } from '@expo/vector-icons';
import { Pressable, StyleSheet, Text } from 'react-native';
import { CourseAdminError } from './courseAdmin';
import { color, ui } from './design';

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
  const foreground = selected || secondary ? (danger ? color.danger : color.accent) : color.paper;
  return (
    <Pressable accessibilityRole="button" accessibilityState={{ selected, disabled }} disabled={disabled}
      onPress={onPress} style={({ pressed }) => [styles.button, secondary && styles.secondary, selected && styles.selected,
        disabled && ui.disabled, pressed && ui.press]}>
      {icon && <Ionicons name={icon} size={17} color={foreground} />}
      <Text style={[styles.buttonText, { color: foreground }]}>{label}</Text>
    </Pressable>
  );
}

const styles = StyleSheet.create({
  button: { minHeight: 44, flexDirection: 'row', justifyContent: 'center', alignItems: 'center', gap: 7, flexShrink: 1,
    paddingHorizontal: 12, paddingVertical: 8, borderRadius: 5, backgroundColor: color.accent, borderWidth: 1, borderColor: color.accent },
  secondary: { backgroundColor: color.paper, borderColor: color.outline },
  selected: { backgroundColor: color.tint, borderColor: color.accent },
  buttonText: { fontWeight: '700', fontSize: 14, flexShrink: 1 },
});
