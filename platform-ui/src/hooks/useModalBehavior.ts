import { useEffect, useRef } from 'react';

const FOCUSABLE_SELECTOR = [
  'a[href]',
  'button:not([disabled])',
  'input:not([disabled]):not([type="hidden"])',
  'select:not([disabled])',
  'textarea:not([disabled])',
  '[tabindex]:not([tabindex="-1"])',
].join(',');

export interface UseModalBehaviorOptions {
  initialFocusRef?: React.RefObject<HTMLElement | null>;
  closeOnEscape?: boolean;
  returnFocusSelector?: string;
}

/**
 * Shared accessible modal/drawer behavior:
 * - locks body scroll while open (restores prior value on cleanup)
 * - focuses initialFocusRef or first focusable element inside the container
 * - traps Tab/Shift+Tab focus inside the container
 * - closes on Escape unless closeOnEscape === false
 * - restores focus to the previously active element on close
 */
export function useModalBehavior(
  open: boolean,
  onClose: () => void,
  opts?: UseModalBehaviorOptions,
) {
  const containerRef = useRef<HTMLDivElement | null>(null);
  const onCloseRef = useRef(onClose);
  const closeOnEscape = opts?.closeOnEscape !== false;
  const initialFocusRef = opts?.initialFocusRef;
  const returnFocusSelector = opts?.returnFocusSelector;

  onCloseRef.current = onClose;

  useEffect(() => {
    if (!open) return;

    const prevActive = document.activeElement as HTMLElement | null;
    const prevOverflow = document.body.style.overflow;
    document.body.style.overflow = 'hidden';

    const focusInitial = () => {
      const container = containerRef.current;
      // A keyboard user can already be inside the portal by this animation frame.
      if (!container || container.contains(document.activeElement)) return;
      const top = Array.from(document.querySelectorAll('[role="dialog"][aria-modal="true"]')).pop();
      if (top && !top.contains(container)) return;
      if (initialFocusRef?.current?.getClientRects().length) {
        initialFocusRef.current.focus();
        return;
      }
      const first = Array.from(container.querySelectorAll<HTMLElement>(FOCUSABLE_SELECTOR))
        .find(element => element.getClientRects().length > 0);
      if (first) {
        first.focus();
      } else {
        container.setAttribute('tabindex', '-1');
        container.focus();
      }
    };

    // Wait a tick so portals are mounted before focusing
    const rafId = window.requestAnimationFrame(focusInitial);

    const handleKeyDown = (e: KeyboardEvent) => {
      // 僅最上層對話框可消費 Escape 和 Tab。
      const stack = document.querySelectorAll<HTMLElement>('[role="dialog"][aria-modal="true"]');
      const top = stack[stack.length-1];
      if (top && containerRef.current && !top.contains(containerRef.current)) return;
      if (e.defaultPrevented) return;
      if (e.key === 'Escape' && closeOnEscape) {
        e.preventDefault();
        e.stopPropagation();
        onCloseRef.current();
        return;
      }

      if (e.key === 'Tab') {
        const container = containerRef.current;
        if (!container) return;
        const focusables = Array.from(container.querySelectorAll<HTMLElement>(FOCUSABLE_SELECTOR)).filter(
          (el) => el.offsetParent !== null || el === document.activeElement,
        );
        if (focusables.length === 0) {
          e.preventDefault();
          return;
        }
        const first = focusables[0];
        const last = focusables[focusables.length - 1];
        const active = document.activeElement as HTMLElement | null;

        if (e.shiftKey) {
          if (!active || !container.contains(active) || active === first) {
            e.preventDefault();
            last.focus();
          }
        } else {
          if (!active || !container.contains(active) || active === last) {
            e.preventDefault();
            first.focus();
          }
        }
      }
    };

    window.addEventListener('keydown', handleKeyDown);
    return () => {
      window.cancelAnimationFrame(rafId);
      window.removeEventListener('keydown', handleKeyDown);
      document.body.style.overflow = prevOverflow;
      // A responsive navigation change can hide the original trigger while the modal is open.
      const available = (el: HTMLElement) => el.isConnected && el !== document.body &&
        !el.closest('[inert], [hidden]') && !el.matches(':disabled') &&
        el.getClientRects().length > 0 && getComputedStyle(el).visibility === 'visible';
      if (prevActive && available(prevActive)) {
        prevActive.focus();
      } else if (returnFocusSelector) {
        Array.from(document.querySelectorAll<HTMLElement>(returnFocusSelector)).find(available)?.focus();
      }
    };
  }, [open, closeOnEscape, initialFocusRef, returnFocusSelector]);

  return containerRef;
}
