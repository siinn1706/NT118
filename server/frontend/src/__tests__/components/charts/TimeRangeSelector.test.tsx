import { describe, it, expect, vi } from 'vitest';
import { render, screen, fireEvent } from '@testing-library/react';
import { TimeRangeSelector } from '@/components/charts/TimeRangeSelector';
import { IntlWrapper } from '@/__tests__/test-utils';

describe('TimeRangeSelector', () => {
  it('renders 7d, 30d, 90d buttons', () => {
    render(<TimeRangeSelector value="7d" onChange={vi.fn()} />, { wrapper: IntlWrapper });
    expect(screen.getByText('7 ngày')).toBeInTheDocument();
    expect(screen.getByText('30 ngày')).toBeInTheDocument();
    expect(screen.getByText('90 ngày')).toBeInTheDocument();
  });

  it('calls onChange with correct period when button clicked', () => {
    const onChange = vi.fn();
    render(<TimeRangeSelector value="7d" onChange={onChange} />, { wrapper: IntlWrapper });
    fireEvent.click(screen.getByText('30 ngày'));
    expect(onChange).toHaveBeenCalledWith('30d');
  });

  it('highlights active period button', () => {
    render(<TimeRangeSelector value="30d" onChange={vi.fn()} />, { wrapper: IntlWrapper });
    const btn = screen.getByText('30 ngày');
    // Active button has variant="default", non-active has variant="outline"
    expect(btn.closest('button')).toHaveAttribute('data-variant', 'default');
  });

  it('shows the custom button only where a custom range is supported', () => {
    const { rerender } = render(<TimeRangeSelector value="7d" onChange={vi.fn()} />, { wrapper: IntlWrapper });
    expect(screen.queryByText('Tùy chỉnh')).not.toBeInTheDocument();
    rerender(<TimeRangeSelector value="7d" onChange={vi.fn()} onCustomRange={vi.fn()} />);
    expect(screen.getByText('Tùy chỉnh')).toBeInTheDocument();
  });

  it('applies a custom range and refuses one that ends before it starts', () => {
    const onCustomRange = vi.fn();
    render(<TimeRangeSelector value="7d" onChange={vi.fn()} onCustomRange={onCustomRange} />, { wrapper: IntlWrapper });
    fireEvent.click(screen.getByText('Tùy chỉnh'));
    fireEvent.change(screen.getByLabelText('Từ ngày'), { target: { value: '2026-12-10' } });
    fireEvent.change(screen.getByLabelText('Đến ngày'), { target: { value: '2026-12-01' } });
    expect(screen.getByRole('alert')).toBeInTheDocument();
    expect(screen.getByText('Áp dụng')).toBeDisabled();

    fireEvent.change(screen.getByLabelText('Đến ngày'), { target: { value: '2026-12-20' } });
    fireEvent.click(screen.getByText('Áp dụng'));
    expect(onCustomRange).toHaveBeenCalledWith('2026-12-10', '2026-12-20');
  });
});
