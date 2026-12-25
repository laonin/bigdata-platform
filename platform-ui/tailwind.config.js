/** @type {import('tailwindcss').Config} */
export default {
  darkMode: 'class',
  content: ['./index.html', './src/**/*.{js,ts,jsx,tsx}'],
  theme: {
    extend: {
      fontFamily: {
        sans: [
          'Inter',
          'PingFang TC',
          'Microsoft JhengHei UI',
          'PingFang SC',
          'Microsoft YaHei UI',
          'system-ui',
          'sans-serif',
        ],
        mono: ['JetBrains Mono', 'Fira Code', 'Cascadia Code', 'Consolas', 'monospace'],
      },
      colors: {
        obsidian: {
          950: '#060B16',
          900: '#0B1222',
          850: '#101A30',
          800: '#16233E',
        },
      },
      boxShadow: {
        glow: '0 0 40px -12px rgba(6, 182, 212, 0.35)',
        'glow-emerald': '0 0 32px -12px rgba(16, 185, 129, 0.45)',
        'glow-indigo': '0 0 36px -12px rgba(99, 102, 241, 0.4)',
        'day-card': '0 10px 30px -10px rgba(15, 23, 42, 0.08), 0 2px 6px -2px rgba(15, 23, 42, 0.04)',
      },
      keyframes: {
        flowDash: {
          '0%': { strokeDashoffset: '32' },
          '100%': { strokeDashoffset: '0' },
        },
        flowDashReverse: {
          '0%': { strokeDashoffset: '0' },
          '100%': { strokeDashoffset: '32' },
        },
        pulseSoft: {
          '0%, 100%': { opacity: '0.6', transform: 'scale(1)' },
          '50%': { opacity: '1', transform: 'scale(1.06)' },
        },
      },
      animation: {
        'flow-dash': 'flowDash 1.4s linear infinite',
        'flow-dash-reverse': 'flowDashReverse 1.8s linear infinite',
        'pulse-soft': 'pulseSoft 2.8s ease-in-out infinite',
      },
    },
  },
  plugins: [],
};
