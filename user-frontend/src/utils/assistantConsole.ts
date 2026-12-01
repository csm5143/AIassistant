export const consoleSections = [
  { name: 'dashboard', label: '仪表盘' },
  { name: 'chat-logs', label: '对话日志' },
  { name: 'tool-logs', label: '工具调用日志' },
  { name: 'evaluations', label: '评测看板' },
  { name: 'configs', label: 'API 配置' },
] as const

export type ConsoleSection = typeof consoleSections[number]['name']

export function consoleSection(value: unknown): ConsoleSection | undefined {
  return consoleSections.find(section => section.name === value)?.name
}
