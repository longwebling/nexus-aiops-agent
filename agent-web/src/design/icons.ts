import type { Component } from 'vue'
import {
  Activity,
  AlertTriangle,
  Bot,
  Bug,
  CheckCircle2,
  ChevronDown,
  ChevronRight,
  ChevronUp,
  Circle,
  Clock,
  Coins,
  Copy,
  Cpu,
  Crosshair,
  Database,
  FlaskConical,
  GitCommitHorizontal,
  History,
  Inbox,
  Layers,
  LayoutDashboard,
  Lightbulb,
  Loader2,
  Merge,
  MinusCircle,
  Plus,
  Radar,
  RefreshCw,
  RotateCcw,
  ScrollText,
  Search,
  Server,
  ShieldAlert,
  ShieldCheck,
  SlidersHorizontal,
  Stethoscope,
  Timer,
  UserCheck,
  Waves,
  Wifi,
  WifiOff,
  Workflow,
  Wrench,
  XCircle,
  Zap
} from 'lucide-vue-next'
import type { EvidenceSource, FaultScenarioCode } from '@/types/incident'

export {
  Radar as IconBrand,
  LayoutDashboard as IconNavOverview,
  Stethoscope as IconNavIncidents,
  FlaskConical as IconNavEval,
  Plus as IconNew,
  Zap as IconInject,
  RotateCcw as IconRecover,
  RefreshCw as IconRefresh,
  Copy as IconCopy,
  SlidersHorizontal as IconOptions,
  ChevronDown as IconExpand,
  ChevronUp as IconCollapse,
  ChevronRight as IconNext,
  Search as IconSearch,
  Server as IconService,
  Cpu as IconThreadPool,
  Waves as IconTraffic,
  Workflow as IconTriage,
  ScrollText as IconSrcLog,
  Database as IconSrcSql,
  GitCommitHorizontal as IconSrcGit,
  Activity as IconSrcMetrics,
  Merge as IconMerge,
  Crosshair as IconRootCause,
  Lightbulb as IconAdvice,
  Clock as IconTimeline,
  ShieldCheck as IconVerify,
  ShieldAlert as IconApprovalPending,
  UserCheck as IconApprovalDone,
  History as IconAudit,
  Wrench as IconTool,
  Wifi as IconConnected,
  WifiOff as IconDisconnected,
  CheckCircle2 as IconOk,
  XCircle as IconFail,
  Loader2 as IconRunning,
  AlertTriangle as IconWarn,
  MinusCircle as IconSkip,
  Circle as IconIdle,
  Inbox as IconEmpty,
  Timer as IconLatency,
  Coins as IconTokens,
  Database as IconScenarioSlowSql,
  Bug as IconScenarioNpe,
  Cpu as IconScenarioPool,
  Layers as IconScenarioCompound,
  Bot as IconScenarioGateway
}

export function sourceIcon(source?: EvidenceSource | string | null): Component {
  switch ((source ?? '').toUpperCase()) {
    case 'LOG':
    case 'LOGS':
      return ScrollText
    case 'SQL':
    case 'MYSQL':
    case 'DB':
      return Database
    case 'GIT':
    case 'CODE':
      return GitCommitHorizontal
    case 'METRICS':
    case 'METRIC':
    case 'PROMETHEUS':
      return Activity
    default:
      return Activity
  }
}

export function scenarioIcon(code?: FaultScenarioCode | string | null): Component {
  switch (code) {
    case 'SCENARIO_01_SLOW_SQL':
      return Database
    case 'SCENARIO_02_PROMO_NPE_COMMIT':
      return Bug
    case 'SCENARIO_03_ASYNC_POOL_EXHAUSTED':
      return Cpu
    case 'SCENARIO_04_COMPOUND_CONFIG_AND_SQL':
      return Layers
    case 'SCENARIO_05_GATEWAY_RATE_LIMIT':
      return Bot
    default:
      return Zap
  }
}
