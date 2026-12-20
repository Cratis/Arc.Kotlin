// Copyright (c) Cratis. All rights reserved.
// Licensed under the MIT license. See LICENSE file in the project root for full license information.

using System.Collections.Concurrent;
using System.Globalization;
using System.Net;
using System.Reactive.Linq;
using System.Reactive.Subjects;
using System.Runtime.InteropServices;
using System.Text.Json;
using Cratis.Arc.Authorization;
using Cratis.Arc.Commands.ModelBound;
using Cratis.Arc.Identity;
using Cratis.Arc.Queries;
using Cratis.Arc.Queries.ModelBound;
using Microsoft.AspNetCore.Hosting.Server;
using Microsoft.AspNetCore.Hosting.Server.Features;
using Microsoft.AspNetCore.Mvc;

CultureInfo.DefaultThreadCurrentCulture = CultureInfo.InvariantCulture;
CultureInfo.DefaultThreadCurrentUICulture = CultureInfo.InvariantCulture;
var builder = WebApplication.CreateBuilder(new WebApplicationOptions { Args = args, EnvironmentName = Environments.Production });
builder.Configuration.Sources.Clear();
builder.Logging.ClearProviders();
builder.WebHost.ConfigureKestrel(options => options.Listen(IPAddress.Loopback, 0));
builder.Services.AddSingleton<HttpConformance.TaskStore>();
builder.Services.AddSingleton<HttpConformance.Conformance.ConformanceLedger>();
builder.Services.AddSingleton<HttpConformance.Conformance.ConformanceLiveSource>();
builder.Services.AddSingleton<HttpConformance.Conformance.ConformanceGuardedSource>();
// Reads the same x-ms-client-principal headers as the JVM samples. No UseAuthorization: Arc's
// AuthorizationFilter decides, as the JVM CommandAuthorizationFilter does.
builder.Services.AddMicrosoftIdentityPlatformIdentityAuthentication();
builder.AddCratisArc(configureOptions: options =>
{
    options.IdentityDetailsProvider = typeof(DefaultIdentityDetailsProvider);
    options.ExposeExceptionDetails = false;
    options.GeneratedApis.RoutePrefix = "api";
    options.GeneratedApis.SegmentsToSkipForRoute = 1;
    options.GeneratedApis.IncludeCommandNameInRoute = true;
    options.GeneratedApis.IncludeQueryNameInRoute = true;
    options.GeneratedApis.EnableQueryHttpMethod = true;
});
await using var app = builder.Build();
app.UseRouting();
app.UseAuthentication();
app.UseWebSockets();
app.UseCratisArc();
await app.StartAsync();
var addresses = app.Services.GetRequiredService<IServer>().Features.Get<IServerAddressesFeature>()
    ?? throw new InvalidOperationException("No server address feature");
Console.WriteLine(JsonSerializer.Serialize(new
{
    kind = "http-conformance-ready",
    baseUrl = addresses.Addresses.Single(),
    runtime = Environment.Version.ToString(),
    coreRuntimeDirectory = RuntimeEnvironment.GetRuntimeDirectory(),
    aspNetCoreAssembly = typeof(WebApplication).Assembly.Location
}));
await app.WaitForShutdownAsync();

namespace HttpConformance
{
    [Command]
    [AllowAnonymous]
    public record CreateTask(string Title)
    {
        public TaskCreated Handle(TaskStore store)
        {
            var task = store.Create(Title);
            return new(task.Id, task.Title);
        }
    }

    [Command]
    [AllowAnonymous]
    public record CompleteTask(string TaskId)
    {
        public TaskView Handle(TaskStore store) => store.Complete(TaskId);
    }

    public record TaskCreated(string Id, string Title);

    [ReadModel]
    [AllowAnonymous]
    public record TaskView(string Id, string Title, bool Completed)
    {
        [Cratis.Arc.Queries.ModelBound.Path("/api/tasks/by-id")]
        public static TaskView? ById(string id, [FromServices] TaskStore store) => store.ById(id);

        [Cratis.Arc.Queries.ModelBound.Path("/api/tasks")]
        public static IEnumerable<TaskView> All([FromServices] TaskStore store) => store.All();
    }

    public sealed class TaskStore
    {
        readonly ConcurrentDictionary<string, TaskView> _tasks = new();
        public TaskView Create(string title)
        {
            var value = new TaskView(Guid.NewGuid().ToString(), title.Trim(), false);
            if (!_tasks.TryAdd(value.Id, value)) throw new InvalidOperationException("Duplicate task identity");
            return value;
        }
        public TaskView? ById(string id) => _tasks.GetValueOrDefault(id);
        public IEnumerable<TaskView> All() => _tasks.Values.OrderBy(task => task.Id).ToArray();
        public TaskView Complete(string id)
        {
            var current = _tasks[id];
            var updated = current with { Completed = true };
            if (!_tasks.TryUpdate(id, updated, current)) throw new InvalidOperationException("Concurrent task mutation");
            return updated;
        }
    }
}

namespace HttpConformance.Conformance
{
    using FluentValidation;

    [Command]
    [AllowAnonymous]
    public record RegisterConformanceItem(string Name)
    {
        public void Handle(ConformanceLedger ledger) => ledger.Register();
    }

    public class RegisterConformanceItemValidator : Cratis.Arc.Commands.CommandValidator<RegisterConformanceItem>
    {
        public RegisterConformanceItemValidator()
        {
            RuleFor(command => command.Name).NotEmpty().WithMessage("A name is required.");
        }
    }

    [Command]
    [Authorize]
    public record AuthenticatedConformanceCommand(string Note)
    {
        public void Handle(ConformanceLedger ledger) => ledger.Authenticated();
    }

    [Command]
    [Authorize(Roles = "conformance-admin")]
    public record AdminConformanceCommand(string Note)
    {
        public void Handle(ConformanceLedger ledger) => ledger.Admin();
    }

    [Command]
    [AllowAnonymous]
    public record RecordConformanceNote(string Label, string? Note)
    {
        public ConformanceNoteEcho Handle(ConformanceLedger ledger)
        {
            ledger.Note();
            return new(Label, Note);
        }
    }

    public record ConformanceNoteEcho(string Label, string? Note);

    [Command]
    [AllowAnonymous]
    public record ApplyConformanceDefault(string Label, string? Channel)
    {
        public ConformanceDefaultEcho Handle(ConformanceLedger ledger)
        {
            ledger.Defaulted();
            return new(Label, Channel);
        }
    }

    public record ConformanceDefaultEcho(string Label, string? Channel);

    [Command]
    [AllowAnonymous]
    public record ScheduleConformanceSlot(string Label, DateTimeOffset At, DateOnly Day, TimeSpan? Length)
    {
        public ConformanceSlotEcho Handle(ConformanceLedger ledger)
        {
            ledger.Slot();
            return new(Label, At, Day, Length);
        }
    }

    public record ConformanceSlotEcho(string Label, DateTimeOffset At, DateOnly Day, TimeSpan? Length);

    [ReadModel]
    [AllowAnonymous]
    public record ConformanceNullableView(string Id, string? Note, int? Count, DateOnly? Day)
    {
        [Cratis.Arc.Queries.ModelBound.Path("/api/conformance/nullable")]
        public static IEnumerable<ConformanceNullableView> Rows() =>
            [new("full", "present", 2, new DateOnly(2026, 3, 4)), new("sparse", null, null, null)];
    }

    [ReadModel]
    [AllowAnonymous]
    public record ConformanceRankedView(string Id, string Title, int Rank)
    {
        static readonly ConformanceRankedView[] RankedRows =
        [
            new("d", "Dogwood", 20),
            new("a", "Aspen", 30),
            new("e", "Elm", 40),
            new("b", "Birch", 10),
            new("c", "Cedar", 50)
        ];

        [Cratis.Arc.Queries.ModelBound.Path("/api/conformance/ranked")]
        public static IQueryable<ConformanceRankedView> Ranked([FromServices] ConformanceLedger ledger)
        {
            ledger.Ranked();
            return RankedRows.AsQueryable();
        }
    }

    [ReadModel]
    [AllowAnonymous]
    public record ConformanceLiveView(string Id, int Revision)
    {
        [Cratis.Arc.Queries.ModelBound.Path("/api/conformance/live")]
        public static ISubject<IEnumerable<ConformanceLiveView>> LiveRevisions([FromServices] ConformanceLiveSource source) =>
            source.Observe();
    }

    [Command]
    [AllowAnonymous]
    public record SetConformanceLive(int Revision)
    {
        public void Handle(ConformanceLiveSource source) => source.Set(Revision);
    }

    [Command]
    [AllowAnonymous]
    public record BurstConformanceLive(int From, int Count)
    {
        public void Handle(ConformanceLiveSource source)
        {
            var count = Math.Clamp(Count, 0, 64);
            for (var offset = 0; offset < count; offset++)
            {
                source.Set(From + offset);
            }
        }
    }

    public sealed class ConformanceLiveSource(ConformanceLedger ledger)
    {
        readonly BehaviorSubject<IEnumerable<ConformanceLiveView>> _subject = new([new ConformanceLiveView("live", 0)]);

        public ISubject<IEnumerable<ConformanceLiveView>> Observe() => new CountingSubject<IEnumerable<ConformanceLiveView>>(_subject, ledger);

        public void Set(int revision) => _subject.OnNext([new ConformanceLiveView("live", revision)]);
    }

    [ReadModel]
    [AllowAnonymous]
    public record ConformanceGuardedView(string Id, int Revision)
    {
        [Cratis.Arc.Queries.ModelBound.Path("/api/conformance/guarded")]
        public static ISubject<IEnumerable<ConformanceGuardedView>> GuardedRevisions([FromServices] ConformanceGuardedSource source) =>
            source.Observe();
    }

    [Command]
    [AllowAnonymous]
    public record SetConformanceGuarded(int Revision)
    {
        public void Handle(ConformanceGuardedSource source) => source.Set(Revision);
    }

    public sealed class ConformanceGuardedSource(ConformanceLedger ledger)
    {
        static readonly AsyncLocal<int?> _emittingRevision = new();
        readonly BehaviorSubject<IEnumerable<ConformanceGuardedView>> _subject = new([new ConformanceGuardedView("guarded", 0)]);

        public static int? EmittingRevision => _emittingRevision.Value;

        public ISubject<IEnumerable<ConformanceGuardedView>> Observe()
        {
            // The pinned guard context has no data; carry the emitted row's revision through its callback.
            var scoped = Observable.Create<IEnumerable<ConformanceGuardedView>>(observer => _subject.Subscribe(rows =>
            {
                var previous = _emittingRevision.Value;
                _emittingRevision.Value = rows.Single().Revision;
                try
                {
                    observer.OnNext(rows);
                }
                finally
                {
                    _emittingRevision.Value = previous;
                }
            }, observer.OnError, observer.OnCompleted));
            var subject = Subject.Create<IEnumerable<ConformanceGuardedView>>(_subject, scoped);
            return new CountingSubject<IEnumerable<ConformanceGuardedView>>(subject, ledger);
        }

        public void Set(int revision) => _subject.OnNext([new ConformanceGuardedView("guarded", revision)]);
    }

    public sealed class ConformanceEmissionGuard(ConformanceLedger ledger) : IGuardObservableQueryEmission
    {
        const int SuppressRevision = 1;
        const int DenyRevision = 3;

        // Arc 22.14.0 gives guards the query name "[NotSet]" for model-bound SSE queries.
        public Task<ObservableQueryEmissionVerdict> Guard(ObservableQueryEmissionContext context)
        {
            if (ConformanceGuardedSource.EmittingRevision is not int revision)
            {
                return Task.FromResult(ObservableQueryEmissionVerdict.Allow);
            }

            var verdict = revision switch
            {
                SuppressRevision => ObservableQueryEmissionVerdict.Suppress,
                DenyRevision => ObservableQueryEmissionVerdict.DenyAndTerminate,
                _ => ObservableQueryEmissionVerdict.Allow
            };
            ledger.RevisionEvaluated(revision, verdict);
            return Task.FromResult(verdict);
        }
    }

    [ReadModel]
    [Authorize]
    public record ConformanceSecuredView(string Id, int Revision)
    {
        [Cratis.Arc.Queries.ModelBound.Path("/api/conformance/secured")]
        public static ISubject<IEnumerable<ConformanceSecuredView>> SecuredRevisions([FromServices] ConformanceLedger ledger)
        {
            ledger.Secured();
            return new BehaviorSubject<IEnumerable<ConformanceSecuredView>>([new ConformanceSecuredView("secured", 0)]);
        }
    }

    public sealed class CountingSubject<T>(ISubject<T> inner, ConformanceLedger ledger) : ISubject<T>
    {
        public void OnNext(T value) => inner.OnNext(value);
        public void OnError(Exception error) => inner.OnError(error);
        public void OnCompleted() => inner.OnCompleted();

        public IDisposable Subscribe(IObserver<T> observer)
        {
            ledger.LiveOpened();
            var subscription = inner.Subscribe(observer);
            var closed = 0;
            return new Release(() =>
            {
                subscription.Dispose();
                if (Interlocked.Exchange(ref closed, 1) == 0)
                {
                    ledger.LiveClosed();
                }
            });
        }

        sealed class Release(Action action) : IDisposable
        {
            public void Dispose() => action();
        }
    }

    public record RevisionEvaluated(int Revision, string Verdict);

    [ReadModel]
    [AllowAnonymous]
    public record ConformanceLedgerView(
        int Register, int Authenticated, int Admin, int Echo, int Note, int Defaulted, int Slot, int Ranked, int Live, int Secured,
        IReadOnlyList<RevisionEvaluated> RevisionsEvaluated)
    {
        [Cratis.Arc.Queries.ModelBound.Path("/api/conformance/ledger")]
        public static ConformanceLedgerView Current([FromServices] ConformanceLedger ledger) => ledger.Snapshot();
    }

    [ReadModel]
    [AllowAnonymous]
    public record ConformanceEcho(int Value)
    {
        [Cratis.Arc.Queries.ModelBound.Path("/api/conformance/echo")]
        public static IEnumerable<ConformanceEcho> Values(int value, [FromServices] ConformanceLedger ledger)
        {
            ledger.Echo();
            return [new ConformanceEcho(value)];
        }
    }

    public sealed class ConformanceLedger
    {
        int _register;
        int _authenticated;
        int _admin;
        int _echo;
        int _note;
        int _defaulted;
        int _slot;
        int _ranked;
        int _live;
        int _secured;
        readonly ConcurrentQueue<RevisionEvaluated> _revisionsEvaluated = new();

        public void Register() => Interlocked.Increment(ref _register);
        public void Authenticated() => Interlocked.Increment(ref _authenticated);
        public void Admin() => Interlocked.Increment(ref _admin);
        public void Echo() => Interlocked.Increment(ref _echo);
        public void Note() => Interlocked.Increment(ref _note);
        public void Defaulted() => Interlocked.Increment(ref _defaulted);
        public void Slot() => Interlocked.Increment(ref _slot);
        public void Ranked() => Interlocked.Increment(ref _ranked);
        public void LiveOpened() => Interlocked.Increment(ref _live);
        public void LiveClosed() => Interlocked.Decrement(ref _live);
        public void Secured() => Interlocked.Increment(ref _secured);
        public void RevisionEvaluated(int revision, ObservableQueryEmissionVerdict verdict) => _revisionsEvaluated.Enqueue(new(revision, verdict switch
        {
            ObservableQueryEmissionVerdict.Suppress => "suppress",
            ObservableQueryEmissionVerdict.DenyAndTerminate => "deny",
            _ => "allow"
        }));
        public ConformanceLedgerView Snapshot() => new(
            Volatile.Read(ref _register), Volatile.Read(ref _authenticated), Volatile.Read(ref _admin), Volatile.Read(ref _echo),
            Volatile.Read(ref _note), Volatile.Read(ref _defaulted), Volatile.Read(ref _slot), Volatile.Read(ref _ranked),
            Volatile.Read(ref _live), Volatile.Read(ref _secured), _revisionsEvaluated.ToArray());
    }
}
