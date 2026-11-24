import sys
path = sys.argv[1]
lines = open(path, errors='ignore').read().split('\n')
i = [k for k, l in enumerate(lines) if l.startswith('---PROFILEDATA---')][0]
hdr = [h for h in lines[i + 1].split(',') if h]
rows = []
for l in lines[i + 2:]:
    if not l or l.startswith('---') or l.startswith('View '):
        break
    if l.count(',') < 10:
        break
    rows.append(l.rstrip(',').split(','))
idx = {h: k for k, h in enumerate(hdr)}


def col(r, n):
    return int(r[idx[n]])


def stats(name, vals):
    vals = sorted(vals)
    def p(q):
        return vals[min(int(len(vals) * q), len(vals) - 1)]
    print(f'{name:32s} n={len(vals):4d} p50={p(.5)/1e6:7.1f}ms p90={p(.9)/1e6:7.1f}ms p99={p(.99)/1e6:7.1f}ms max={vals[-1]/1e6:7.1f}ms')


tot = [col(r, 'FrameCompleted') - col(r, 'IntendedVsync') for r in rows]
stats('total frame (Completed-Vsync)', tot)
stats('input->handle', [col(r, 'HandleInputStart') - col(r, 'IntendedVsync') for r in rows])
stats('handle->anim', [col(r, 'AnimationStart') - col(r, 'HandleInputStart') for r in rows])
stats('anim->performTraversals', [col(r, 'PerformTraversalsStart') - col(r, 'AnimationStart') for r in rows])
stats('performTrav->draw', [col(r, 'DrawStart') - col(r, 'PerformTraversalsStart') for r in rows])
stats('draw->syncQueued', [col(r, 'SyncQueued') - col(r, 'DrawStart') for r in rows])
stats('syncQueued->syncStart', [col(r, 'SyncStart') - col(r, 'SyncQueued') for r in rows])
stats('syncStart->issueDraw', [col(r, 'IssueDrawCommandsStart') - col(r, 'SyncStart') for r in rows])
stats('issueDraw->swapBuffers', [col(r, 'SwapBuffers') - col(r, 'IssueDrawCommandsStart') for r in rows])
stats('swap->completed(gpuwait)', [col(r, 'FrameCompleted') - col(r, 'SwapBuffers') for r in rows])
stats('dequeueBuf', [col(r, 'DequeueBufferDuration') for r in rows])
stats('queueBuf', [col(r, 'QueueBufferDuration') for r in rows])
