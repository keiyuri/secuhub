import { describe, it, expect, vi } from 'vitest';
import activity from '../../main/resources/static/js/user-activity.js';

const { createActivityReporter } = activity;

describe('사용자 입력 알림', () => {
  it('첫 입력은 바로 알리고 이후는 간격마다 한 번만 알린다', () => {
    let time = 0;
    const send = vi.fn();
    const report = createActivityReporter(send, () => time, 30000);

    report();
    time = 29999;
    report();
    expect(send).toHaveBeenCalledTimes(1);

    time = 30000;
    report();
    expect(send).toHaveBeenCalledTimes(2);
  });
});
