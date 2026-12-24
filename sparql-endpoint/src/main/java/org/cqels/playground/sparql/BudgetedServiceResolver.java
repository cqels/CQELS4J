package org.cqels.playground.sparql;

import org.eclipse.rdf4j.query.algebra.evaluation.federation.FederatedService;
import org.eclipse.rdf4j.repository.sparql.federation.RepositoryFederatedService;
import org.eclipse.rdf4j.repository.sparql.federation.SPARQLFederatedService;
import org.eclipse.rdf4j.repository.sparql.federation.SPARQLServiceResolver;

/**
 * RDF4J's {@code SERVICE} resolver, with the limits of the query kept on every request it makes.
 *
 * <p>The limits of one query ({@link TimedServiceClient.Budget}: its deadline, requests and bytes)
 * are found through the thread that makes a request. RDF4J 4.3.8 makes them all on the query's own
 * thread. RDF4J 5.3.3 makes the batched requests of a join on a thread of their own, where there was
 * no budget to find: they were not counted, and a limit they ran into under {@code SILENT} was
 * answered 200. The services made here hand the budget to that thread.
 *
 * <p>It limits nothing by itself: {@link SparqlEndpointLauncher#limitOutboundRequests} installs the
 * client that does.
 */
public final class BudgetedServiceResolver extends SPARQLServiceResolver {

    /** Whether this RDF4J makes a join's requests on another thread: 4.3.8 does not, 5.2.2 and 5.3.3 do. */
    private static final boolean BATCHES_ON_ANOTHER_THREAD = batchesOnAnotherThread();

    /** Whether this RDF4J calls {@link BudgetedService#wrap}: 5.3.3 does, 5.2.2 has nothing like it. */
    private static final boolean HANDS_OVER = java.util.Arrays
            .stream(RepositoryFederatedService.class.getDeclaredMethods())
            .anyMatch(m -> m.getName().equals("wrap"));

    private static boolean batchesOnAnotherThread() {
        try {
            Class<?> batches = Class.forName(RepositoryFederatedService.class.getName() + "$BatchingServiceIteration",
                    false, RepositoryFederatedService.class.getClassLoader());
            return java.util.Arrays.stream(batches.getDeclaredFields())
                    .anyMatch(f -> java.util.concurrent.Executor.class.isAssignableFrom(f.getType()));
        } catch (ClassNotFoundException e) {
            return true;   // an RDF4J not seen before: not assumed to be safe
        }
    }

    /** Whether every request made through {@code resolver} finds the budget of its query. */
    static boolean keepsBudget(Object resolver) {
        return !BATCHES_ON_ANOTHER_THREAD || HANDS_OVER && resolver instanceof BudgetedServiceResolver;
    }

    @Override
    protected FederatedService createService(String serviceUrl) {
        return new BudgetedService(serviceUrl, getHttpClientSessionManager());
    }

    static final class BudgetedService extends SPARQLFederatedService {
        BudgetedService(String serviceUrl, org.eclipse.rdf4j.http.client.HttpClientSessionManager client) {
            super(serviceUrl, client);
        }

        /**
         * RDF4J 5.3.3 passes a join's batches through here on the query's thread, before another thread
         * runs them. No {@code @Override}: RDF4J 4.3.8 has no such method, and never calls it.
         */
        protected Runnable wrap(Runnable batches) {
            TimedServiceClient.Budget budget = TimedServiceClient.Budget.CURRENT.get();
            return budget == null ? batches : () -> budget.runWith(batches);
        }
    }
}
