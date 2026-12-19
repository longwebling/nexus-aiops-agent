/** @type {import('tailwindcss').Config} */
export default {
  content: ['./index.html', './src/**/*.{vue,js,ts,jsx,tsx}'],
  theme: {
    extend: {
      colors: {
        canvas: 'var(--c-canvas)',
        surface: 'var(--c-surface)',
        'surface-2': 'var(--c-surface-2)',
        line: 'var(--c-border)',
        'line-strong': 'var(--c-border-strong)',
        fg: 'var(--c-text-1)',
        'fg-muted': 'var(--c-text-2)',
        'fg-subtle': 'var(--c-text-3)',
        brand: {
          DEFAULT: 'var(--c-brand)',
          soft: 'var(--c-brand-soft)'
        },
        success: {
          DEFAULT: 'var(--c-success)',
          soft: 'var(--c-success-soft)'
        },
        warning: {
          DEFAULT: 'var(--c-warning)',
          soft: 'var(--c-warning-soft)'
        },
        danger: {
          DEFAULT: 'var(--c-danger)',
          soft: 'var(--c-danger-soft)'
        }
      },
      fontFamily: {
        sans: ['"Inter"', '-apple-system', '"Segoe UI"', '"PingFang SC"', '"Microsoft YaHei"', 'sans-serif'],
        mono: ['"JetBrains Mono"', 'Consolas', 'monospace']
      }
    }
  },
  corePlugins: {
    preflight: false
  },
  plugins: []
}
