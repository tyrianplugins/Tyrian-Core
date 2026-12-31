"""Trains the small network that judges how a player aims in a fight.

Usage: train.py <folder with legit.csv and cheater.csv> <output folder>
Data: "Aim Dataset for Minecraft" by FinalBoolean, MIT licence, https://www.kaggle.com/datasets/finalboolean/aim-dataset-for-minecraft
Players are split, so every number in the report comes from people the network has never seen.
"""
import json, sys, time
from pathlib import Path
import numpy as np, polars as pl, torch
from torch import nn

SOURCE, OUT = Path(sys.argv[1]), Path(sys.argv[2])
OUT.mkdir(parents=True, exist_ok=True)
TICKS, WARM, GROUP = 40, 20, 8
rng = np.random.default_rng(7)
torch.manual_seed(7)
wrap = lambda a: (a + 180) % 360 - 180


def load(name):
    t = pl.scan_csv(SOURCE / name).select(
        pl.col('uuid').cast(pl.Categorical), pl.col('yaw', 'pitch', 'target_x', 'target_y', 'target_z', 'position_x', 'position_y', 'position_z').cast(pl.Float32),
        'time', 'new_sequence').collect().sort('uuid', 'time', maintain_order=True)
    yaw, pitch, tx, ty, tz, px, py, pz = (t[c].to_numpy().astype(np.float32) for c in ('yaw', 'pitch', 'target_x', 'target_y', 'target_z', 'position_x', 'position_y', 'position_z'))
    player, when, fresh = t['uuid'].to_physical().to_numpy(), t['time'].to_numpy(), t['new_sequence'].to_numpy()
    names = t['uuid'].cast(pl.String).to_numpy()
    dx, dz = tx - px, tz - pz
    dy = ty + 0.9 - (py + 1.62)
    flat = np.hypot(dx, dz)
    data = dict(yaw=yaw, pitch=pitch, aim_yaw=np.degrees(np.arctan2(-dx, dz)), aim_pitch=-np.degrees(np.arctan2(dy, flat)), distance=np.sqrt(flat ** 2 + dy ** 2))
    gap = np.diff(when, prepend=when[0])
    stop = fresh | (np.diff(player.astype(np.int64), prepend=-1) != 0) | (gap > 200) | (gap < 0) | (np.abs(np.diff(tx, prepend=tx[0])) + np.abs(np.diff(tz, prepend=tz[0])) > 6)
    starts = np.flatnonzero(stop)
    ends = np.append(starts[1:], len(yaw))
    size = TICKS + WARM
    index = np.concatenate([np.arange(s, e - size + 1, TICKS) for s, e in zip(starts, ends) if e - s >= size])
    print(name, len(yaw), 'rows', len(starts), 'sequences', len(index), 'windows', flush=True)
    windows = {k: np.stack([v[index + i] for i in range(size)], 1) for k, v in data.items()}
    return windows, names[index], when[index]


def fighting(w):
    """The same rule as on the server: close to the target, roughly looking at it, and moving the mouse."""
    error = np.abs(wrap(w['aim_yaw'][:, WARM:] - w['yaw'][:, WARM:])).mean(1)
    moved = np.abs(wrap(np.diff(w['yaw'][:, WARM:], axis=1))).sum(1)
    distance = w['distance'][:, WARM:]
    return (error < 45) & (moved > 15) & (distance.mean(1) < 6) & (distance.mean(1) > 0.5)


def features(w):
    s = slice(WARM, None)
    turn = lambda a: wrap(np.diff(a, axis=1))[:, WARM - 1:]
    f = lambda a, scale: np.arcsinh(a / scale)
    return np.stack([f(turn(w['yaw']), 2), f(np.diff(w['pitch'], axis=1)[:, WARM - 1:], 2), f(wrap(w['aim_yaw'][:, s] - w['yaw'][:, s]), 5), f(w['aim_pitch'][:, s] - w['pitch'][:, s], 5),
                     f(turn(w['aim_yaw']), 2), f(np.diff(w['aim_pitch'], axis=1)[:, WARM - 1:], 2), w['distance'][:, s] / 4], 1).astype(np.float32)


FAMILIES = ('lock', 'smooth', 'limited', 'spring', 'assist', 'wander')


def cheat(w, family):
    """Lets a cheat aim on the real movement of two real players."""
    n, size = w['yaw'].shape
    u = lambda low, high: rng.uniform(low, high, n).astype(np.float32)
    delay = rng.integers(0, 3, n)
    pick = np.maximum(np.arange(size)[None] - delay[:, None], 0)
    goal_yaw, goal_pitch = np.take_along_axis(w['aim_yaw'], pick, 1), np.take_along_axis(w['aim_pitch'], pick, 1)
    yaw, pitch = np.empty((n, size), np.float32), np.empty((n, size), np.float32)
    yaw[:, 0], pitch[:, 0] = w['yaw'][:, 0], w['pitch'][:, 0]
    step = (u(0, 1) * 0.6 + 0.2) ** 3 * 1.2
    stepped = rng.random(n) < 0.6
    noise, gain, gain2, limit, drag, share, fov = u(0, 1.2), u(0.12, 0.7), u(0.08, 0.6), u(6, 45), u(0.3, 0.7), u(0.1, 0.5), u(20, 90)
    offset = [np.zeros(n, np.float32), np.zeros(n, np.float32)]
    speed = [np.zeros(n, np.float32), np.zeros(n, np.float32)]
    vertical = rng.random(n) < 0.75  # some cheats only turn sideways
    own_yaw, own_pitch = wrap(np.diff(w['yaw'], axis=1)), np.diff(w['pitch'], axis=1)
    for i in range(1, size):
        wobble = rng.normal(0, 1, (2, n)).astype(np.float32)
        offset = [o * 0.85 + wobble[k] * (2.2, 3)[k] * 0.5 for k, o in enumerate(offset)]
        ey, ep = wrap(goal_yaw[:, i] - yaw[:, i - 1]), goal_pitch[:, i] - pitch[:, i - 1]
        if family == 'lock':
            my, mp = ey + wobble[0] * noise, ep + wobble[1] * noise
        elif family == 'smooth':
            my, mp = ey * gain + wobble[0] * noise * 0.5, ep * gain2 + wobble[1] * noise * 0.5
        elif family == 'limited':
            cap = limit * (1 + 0.3 * wobble[0])
            my, mp = np.clip(ey, -cap, cap), np.clip(ep, -cap * 0.6, cap * 0.6)
        elif family == 'spring':
            speed = [speed[0] * drag + ey * gain * 0.6, speed[1] * drag + ep * gain2 * 0.6]
            my, mp = speed[0] + wobble[0] * noise * 0.3, speed[1] + wobble[1] * noise * 0.3
        elif family == 'assist':
            near = np.abs(ey) < fov
            my, mp = own_yaw[:, i - 1] + ey * share * near, own_pitch[:, i - 1] + ep * share * 0.6 * near
        else:
            my, mp = (ey + offset[0]) * np.maximum(gain, 0.35), (ep + offset[1]) * np.maximum(gain2, 0.3)
        mp = np.where(vertical, mp, own_pitch[:, i - 1])
        my, mp = np.where(stepped, np.round(my / step) * step, my), np.where(stepped, np.round(mp / step) * step, mp)
        yaw[:, i], pitch[:, i] = yaw[:, i - 1] + my, np.clip(pitch[:, i - 1] + mp, -90, 90)
    return {**w, 'yaw': yaw, 'pitch': pitch}


class Net(nn.Module):
    def __init__(self):
        super().__init__()
        self.a, self.b, self.c = nn.Conv1d(7, 24, 5), nn.Conv1d(24, 32, 5, stride=2), nn.Conv1d(32, 32, 3, stride=2)
        self.d, self.e = nn.Linear(64, 32), nn.Linear(32, 1)

    def forward(self, x):
        for layer in (self.a, self.b, self.c):
            x = torch.relu(layer(x))
        return self.e(torch.relu(self.d(torch.cat([x.mean(2), x.amax(2)], 1))))[:, 0]


def fit(x, y, weight, epochs=10):
    net = Net()
    optimizer = torch.optim.AdamW(net.parameters(), 2e-3, weight_decay=1e-3)
    x, y, weight = torch.from_numpy(x), torch.from_numpy(y), torch.from_numpy(weight)
    steps = epochs * (len(x) // 512)
    schedule = torch.optim.lr_scheduler.OneCycleLR(optimizer, 4e-3, total_steps=steps + 1)
    for epoch in range(epochs):
        order, total = torch.randperm(len(x)), 0
        for i in range(len(x) // 512):
            b = order[i * 512:(i + 1) * 512]
            loss = (nn.functional.binary_cross_entropy_with_logits(net(x[b]), y[b], reduction='none') * weight[b]).mean()
            optimizer.zero_grad(); loss.backward(); optimizer.step(); schedule.step()
            total += loss.item()
        print('epoch', epoch, round(total / (len(x) // 512), 4), flush=True)
    return net.eval()


def judge(net, x):
    with torch.no_grad():
        return np.concatenate([net(torch.from_numpy(x[i:i + 8192])).numpy() for i in range(0, len(x), 8192)] or [np.zeros(0)])


def groups(score, who, when):
    """Average of GROUP windows in a row, as on the server. One list per player."""
    result = {}
    order = np.lexsort((when, who))
    score, who = np.clip(score[order], -8, 8), who[order]
    for name, first, count in zip(*np.unique(who, return_index=True, return_counts=True)):
        if count >= GROUP:
            result[name] = np.convolve(score[first:first + count], np.ones(GROUP) / GROUP, 'valid')
    return result


started = time.time()
real, who, when = load('legit.csv')
keep = fighting(real)
real, who, when = {k: v[keep] for k, v in real.items()}, who[keep], when[keep]
fake, fake_who, fake_when = load('cheater.csv')
keep = fighting(fake)
fake, fake_who, fake_when = {k: v[keep] for k, v in fake.items()}, fake_who[keep], fake_when[keep]
people = np.unique(who); rng.shuffle(people)
cut = [int(len(people) * 0.6), int(len(people) * 0.8)]
part = lambda names, group: np.isin(names, group)
train_people, tune_people, test_people = people[:cut[0]], people[cut[0]:cut[1]], people[cut[1]:]
print('fighting windows', len(who), 'from', len(people), 'players;', len(fake_who), 'of the cheats in the data set;', round(time.time() - started), 's', flush=True)
take = lambda w, m: {k: v[m] for k, v in w.items()}


def prepare(people, limit, families, with_dataset):
    mask = np.flatnonzero(part(who, people))
    if len(mask) > limit: mask = np.sort(rng.choice(mask, limit, replace=False))
    base = take(real, mask)
    xs, ys = [features(base)], [np.zeros(len(mask), np.float32)]
    share = np.array_split(rng.permutation(len(mask)), len(families))
    for family, rows in zip(families, share):
        c = cheat(take(base, rows), family)
        c = take(c, fighting(c))
        xs.append(features(c)); ys.append(np.ones(len(c['yaw']), np.float32))
    if with_dataset:
        rows = np.flatnonzero(part(fake_who, people))
        rows = rng.choice(rows, min(len(rows), limit // 3), replace=False)
        xs.append(features(take(fake, rows))); ys.append(np.ones(len(rows), np.float32))
    y = np.concatenate(ys)
    weight = np.where(y > 0, 0.5 / y.mean(), 0.5 / (1 - y.mean())).astype(np.float32)
    return np.concatenate(xs), y, weight


def report(net, title):
    legit = lambda people: groups(judge(net, features(take(real, part(who, people)))), who[part(who, people)], when[part(who, people)])
    tune, test = legit(tune_people), legit(test_people)
    # The alarm goes off above the worst honest player of the tuning group, plus some room.
    limit = max(v.max() for v in tune.values()) + 0.5
    lines = [f'### {title}', f'Threshold {limit:.2f}. Honest players the network never saw: {len(test)}, {sum(len(v) + GROUP - 1 for v in test.values()) * 2 / 3600:.1f} hours of fighting.',
             f'Wrongly suspected at the threshold: **{sum(v.max() > limit for v in test.values())}**, at threshold - 1: {sum(v.max() > limit - 1 for v in test.values())}', '',
             '| Cheat | Players caught | 16-second stretches over the threshold |', '|---|---|---|']
    mask = np.flatnonzero(part(who, test_people))
    for family in FAMILIES + ('data set',):
        if family == 'data set':
            m = part(fake_who, test_people); x, names, times = features(take(fake, m)), fake_who[m], fake_when[m]
        else:
            c = cheat(take(real, mask), family); f = fighting(c); x, names, times = features(take(c, f)), who[mask][f], when[mask][f]
        g = groups(judge(net, x), names, times)
        lines.append(f'| {family} | {np.mean([v.max() > limit for v in g.values()]) * 100:.1f}% of {len(g)} | {np.mean(np.concatenate(list(g.values())) > limit) * 100:.1f}% |')
    print('\n'.join(lines), flush=True)
    return limit, lines


# Honest question first: does it find a kind of cheat that it was never shown?
lines = []
for hidden in ('data set', 'spring'):
    net = fit(*prepare(train_people, 200_000, [f for f in FAMILIES if f != hidden], hidden != 'data set'), epochs=6)
    lines += report(net, f'Trained without "{hidden}"')[1] + ['']
net = fit(*prepare(train_people, 400_000, FAMILIES, True), epochs=14)
limit, last = report(net, 'Final network')
(OUT / 'report.md').write_text('\n'.join(last + [''] + lines))

example = features(take(real, np.arange(2))), features(cheat(take(real, np.arange(2)), 'smooth'))
example = np.concatenate(example)
flat = np.concatenate([p.detach().numpy().ravel() for p in net.parameters()]).astype('>f4')
(OUT / 'aim.bin').write_bytes(flat.tobytes())
(OUT / 'aim-test.bin').write_bytes(np.concatenate([example.ravel(), judge(net, example)]).astype('>f4').tobytes())
print('weights', [list(p.shape) for p in net.parameters()], len(flat), 'threshold', limit, round(time.time() - started), 's')
